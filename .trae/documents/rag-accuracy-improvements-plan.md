# RAG 检索准确性五项改进实施计划

## Context

围绕 `StructureAwareChunker.splitText()` 讨论确认的五项准确性改进，用户要求全部实现：
1. **修复截断丢字**：`flushPacked()` 中 `packed.substring(0, chunkSize)` 会直接丢弃溢出内容（数据损失）；
2. **句子边界切分**：超长段落目前按纯字符滑动窗口切，句子被拦腰切断；
3. **Small-to-big 父子分块**：小块召回、父块生成（用户已确认方案）；
4. **语义分块**：embedding 相似度决定切分点（默认关闭，可配置开启）；
5. **检索端增强 + 评测**：长表格按"行组+重复表头"切分替代硬截断；新建 rag-eval 评测模块（用户已确认独立模块形态，指标定义写成说明文档）。

**已确认的关键架构决策**：检索真实链路在 rag-pipeline（`rag_chunks` 索引 + 朴素滑动窗口切分），精细的 StructureAwareChunker 在 rag-ingestion（`rag_ingestion_chunks` 索引，不参与检索）。用户选择 **rag-pipeline 添加 maven 依赖复用 rag-ingestion 的分块器**，避免两处逻辑漂移。

---

## 一、rag-ingestion 改动

### 1.1 `chunk/StructureAwareChunker.java`
- **修 flushPacked 丢字**：签名加 `overlap` 参数，溢出不丢弃——
  `while (packed.length() > chunkSize) { pieces.add(packed.substring(0, chunkSize)); packed.delete(0, chunkSize - overlap); }`，剩余内容进入下一块，保留 overlap 语义。
- **句子边界切分**：新增 `splitBySentences(String text, int chunkSize, int overlap)`，超长段落按句末标点（`。！？；!?;` 等，保留分隔符）切句后以句为单位贪心打包；单句仍超长才回退字符滑动窗口。`splitText()` 中替换原滑动窗口分支。
- **ChunkOptions 重载**：新增 `chunk(ParsedDocument, ChunkOptions)`，`record ChunkOptions(int chunkSize, int overlap, int maxTableChars, boolean semantic)`；原 `chunk(document)` 委托到它（供 pipeline 按请求覆盖参数）。
- **表格行组切分**：TABLE 块超过 `maxTableChars` 时调 `MarkdownTables.splitTable()`，每组重复表头各成一个 ChunkResult；解析失败回退现有 `truncate()`。

### 1.2 `util/MarkdownTables.java`
新增 `public static List<String> splitTable(String markdown, int maxChars)`：解析表头/分隔行/数据行，数据行贪心分组，每组 ≤ maxChars 且重复表头。

### 1.3 新文件 `chunk/SemanticSplitter.java`
`@Component`，注入 `EmbeddingModel + RagIngestionProperties`。`List<String> split(String text, int chunkSize, int overlap)`：切句 → 批量 embed → 相邻句滑窗(3)余弦相似度序列 → 相似度骤降处（低于 `均值 − dropFactor×σ` 且不低于绝对下限）为切分点 → 句子按切分点分组、组内贪心 ≤ chunkSize。

### 1.4 `config/RagIngestionProperties.java`
追加：`semanticChunking`(默认 false)、`semanticDropFactor`(1.0)、`semanticMinSimilarity`(0.3)。

### 1.5 新文件 `chunk/ParentAggregator.java`
`List<ParentBlock> aggregate(ParsedDocument doc, int parentSize)`，`record ParentBlock(String sectionPath, String text, Integer page)`：按 sectionPath 分组，TEXT/TABLE/IMAGE 块贪心打包至 parentSize（默认 1200）。供 pipeline 复用。

## 二、rag-pipeline 改动

### 2.1 `pom.xml` + 新文件 `config/IngestionChunkerConfig.java`
- pom 添加 `com.zhoubyte:rag-ingestion` 依赖。
- `@Configuration @Import({StructureAwareChunker.class, SemanticSplitter.class, ParentAggregator.class})` + `@EnableConfigurationProperties(RagIngestionProperties.class)`（pipeline 的 application.yaml 增加 `scorpio.ingestion.*` 配置）。**只导入分块相关 bean**，不引入 ingestion 的 ES 配置/ChatClient/ensureIndexRunner，避免冲突。

### 2.2 `model/DocumentChunk.java`
record 末尾追加 `String blockType`、`String parentChunkId`（均可空）。`@JsonIgnoreProperties(ignoreUnknown=true)` 已保证旧 ES 文档反序列化兼容。同步修改所有构造调用点（当前仅 DocumentIngestService）。

### 2.3 `service/DocumentIngestService.java`（父子分块核心）
- 删除朴素 `split()`：`MarkdownParser.fromMarkdown(content)` → `ParentAggregator.aggregate(doc, parentSize)` 出父块 → 每个父块文本经 `StructureAwareChunker.chunk(new ParsedDocument(...), ChunkOptions(request.chunkSize/overlap 覆盖或默认))` 出子块。
- **父块**：`chunkId = docId:p{n}`、`seq = -1`（不分配、不进 RoaringBitmap）、`blockType = "PARENT"`、contentTok/sparse/embedding 为 null；**严禁调用** `idfWeighter.onChunkIndexed()` 与 `filterResolver.onChunkIndexed()`。
- **子块**：正常三路表示 + seq 分配 + `parentChunkId` 字段。
- `ensureIndexRunner` 的 seq 计数器初始化改为**排除 blockType=PARENT 后的文档数**（否则父块虚增 seq）。
- mapping：新索引直接加 `blockType`/`parentChunkId` keyword 字段；旧索引用 `indices().putMapping()` 幂等补字段（无需 reindex）。

### 2.4 三个召回通道排除父块
- `Bm25RecallChannel`/`SparseRecallChannel`：bool 查询加 `mustNot(term("blockType","PARENT"))`（`properties.parentEnabled()` 门控）。
- `DenseRecallChannel`：`knn.filter()` 内嵌 `bool(mustNot + 原 seq terms filter)`。
- 旧文档无 blockType 字段 → term 不命中 → must_not 自动放行，天然兼容。
- 双保险：父块三路表示全空，本身也召回不到。

### 2.5 `service/RagPipelineService.java`
重排后、组装前新增"父子展开"：若 `parentEnabled`，取 top 子块的 `parentChunkId` 保序去重（上限 rerankTopN），新增 `fetchParents(List<String> ids)`（`ids` 查询按 `_id` 拉父块）；取到则 `contextAssembler.assemble(parents)`（ContextAssembler/Citation **零改动**，锚点自动指向父块），取不到父块（旧数据）回退现有子块行为。Trace 增加对应阶段记录。

### 2.6 `config/RagProperties.java` + `application.yaml`
追加 `parent-enabled: true`、`parent-size: 1200`。

### 2.7 恢复样例文档
`samples/*.md` 目前只存在于 `target/classes/samples/`，源目录缺失。从 target 恢复到 `src/main/resources/samples/`（`import-samples` 接口与评测基线依赖）。

## 三、rag-eval 新模块（scorpio-advanced-rag/rag-eval）

父 pom `scorpio-advanced-rag/pom.xml` 的 `<modules>` 加 `rag-eval`。模块为 Spring Boot 应用（`web-application-type=none`，依赖 spring-boot-starter-web（REST 客户端）、elasticsearch-java、jackson）。

```
rag-eval/
  pom.xml
  src/main/java/com/zhoubyte/rag/eval/
    RagEvalApplication.java
    config/EvalProperties.java      # prefix scorpio.eval：pipelineBaseUrl、indexName、es、
                                    #   datasetLocation、topKs=[5,10,20]、mode=retrieval|e2e|all、outputDir
    config/EsClientConfig.java
    dataset/EvalCase.java           # record(question, expectedDocIds[], expectedKeywords[], expectedFacts[], note)
    dataset/DatasetLoader.java
    retrieval/RetrievalEvaluator.java  # 直查 rag_chunks，复刻 bigram 分词 + 三路简化查询 + RRF（类注释标注需与 pipeline 同步维护）
    endtoend/EndToEndEvaluator.java    # POST {pipelineBaseUrl}/ask，解析 answer/citations
    metric/MetricCalculator.java
    report/MarkdownReportWriter.java   # 控制台表格 + Markdown 报告文件
    RagEvalRunner.java              # ApplicationRunner
  src/main/resources/datasets/travel-expense.json、attendance.json  # 共约 10 条
  README.md                          # 指标定义、数据格式、运行步骤（用户明确要求描述清楚）
```

**评测集 JSON schema**：
```json
{"question":"出差住宿标准是多少？","expectedDocIds":["doc-xxx"],"expectedKeywords":["住宿","600元"],"expectedFacts":["每人每天 600 元"],"note":"差旅制度第三章"}
```

**指标定义（写入 README）**：
| 层 | 指标 | 公式 |
|---|---|---|
| 检索层 | Recall@K | topK 命中的期望文档数 / 期望文档总数 |
| 检索层 | MRR | 首个相关文档排名倒数的均值 |
| 检索层 | nDCG@K | Σ rel_i/log2(i+1) ÷ 理想 DCG（二值相关） |
| 检索层 | 关键词命中率 | topK chunk 文本含 expectedKeywords 的 case 占比 |
| 端到端 | 事实命中率 | answer 包含 expectedFacts 子串的比例 |
| 端到端 | 引用正确率 | citations.docId ∈ expectedDocIds 的占比 |
| 端到端 | faithfulness（可选） | LLM 判分，默认关闭 |

**rerank/parent 对比**：通过开关组合（rerankEnabled × parentEnabled）多轮运行，报告并列对比，量化各项改进收益。

## 四、实施顺序与验证

1. **rag-ingestion 分块修复（1+2+表格）** → `mvn -pl scorpio-ai/scorpio-advanced-rag/rag-ingestion compile`；启动后 `POST /documents/preview` 上传样例 md，观察：无丢字、句子完整、超长表格分组带表头。
2. **SemanticSplitter + 配置**（默认关，行为不变；开启后 preview 验证切分点落在主题边界）。
3. **pipeline 复用 + 父子分块**：清空 `rag_chunks` → `POST /documents/import-samples` → `POST /ask` 验证：Trace 中"父子展开"阶段显示父块数、Citation 指向父块、旧索引 putMapping 成功、召回不返回 PARENT 文档。
4. **rag-eval**：先 retrieval 模式（不依赖 pipeline 存活），再 e2e 模式，产出 Markdown 报告。
5. 全程格式化代码（符合项目现有 Java 规范），修复编译警告。

## 五、风险点

- `knn.filter` 内嵌 `must_not` 在 ES 8.x 需实测确认（BM25/Sparse 路径无此问题）。
- 父块上下文膨胀：1200 字 × rerankTopN 5 ≈ 6000 字/请求，靠父块去重上限 + 按最佳子块顺序排序控制。
- rag-eval 复刻分词/RRF 与 pipeline 存在双实现漂移风险（类注释标注同步维护责任）。
- 语义分块开启后 `preview` 接口会调用 Ollama（不再是零模型依赖）。
- DocumentChunk record 构造器变更影响所有调用点（当前仅 DocumentIngestService，可控）。
