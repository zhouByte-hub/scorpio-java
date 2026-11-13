# rag-eval — RAG 检索评测模块

对 `rag_chunks` 索引与 rag-pipeline 的问答链路做量化评测，用于验证分块改进
（句子边界切分、语义分块、small-to-big 父子分块、表格行组切分）与检索开关
（rerank、parent-enabled）的实际收益。**所有调参决策都应以本模块的评测结果为准，
而不是凭感觉**。

## 评测集

- 位置：`src/main/resources/datasets/*.json`（启动时加载目录下全部 JSON 文件）。
- 格式：JSON 数组，每条为一个用例：

```json
{
  "question": "普通员工去北京出差，住宿费每晚最多能报销多少？",
  "expectedDocIds": [],                                 // 可选：精确 docId（docId 为随机 UUID 时可不填）
  "expectedTitles": ["差旅费报销管理制度（2026 修订版）"],  // 按文档标题解析为 docId（推荐）
  "expectedKeywords": ["600 元", "住宿"],                 // 检索层关键词命中判断
  "expectedFacts": ["600"],                              // 端到端答案事实命中判断（子串匹配）
  "note": "城市分类与住宿标准：一线 600 元/晚"
}
```

期望文档支持两种定位方式：`expectedDocIds`（精确 ID）与 `expectedTitles`
（运行时通过 ES title match 查询解析为 docId，可混用）。

## 指标定义

### 检索层（retrieval 模式，直查 ES，不依赖 rag-pipeline 存活）

复刻 pipeline 的三路召回（BM25 / 稀疏 / 稠密）+ RRF 融合后计算：

| 指标 | 定义 |
|---|---|
| Recall@K | topK 结果命中的期望文档数 ÷ 期望文档总数 |
| MRR | 首个相关文档排名的倒数（mean over cases） |
| nDCG@K | Σ rel_i/log2(i+1) ÷ 理想 DCG（二值相关） |
| 关键词命中率 | 全部 `expectedKeywords` 都出现在 topK chunk 原文中的 case 占比 |

与 pipeline 的差异（评测简化）：稀疏通道不做 LLM 同义扩展，直接用查询 bigram
等权检索 `sparse` 字段。`RetrievalEvaluator` 类注释已标注同步维护责任。

### 端到端（e2e 模式，调用 `POST {pipeline-base-url}/ask`）

| 指标 | 定义 |
|---|---|
| 事实命中率 | 答案文本包含 `expectedFacts` 子串的比例（均值） |
| 引用正确率 | 引用列表中存在 docId ∈ 期望文档集合 的 case 占比 |
| 拒答率 | `refused=true` 的 case 占比（应答未覆盖的问题时拒答是正确行为） |

### 对比实验

通过开关组合运行多轮，量化各项改进收益：

```bash
# 1. 关闭父子展开基线（rag-pipeline application.yaml: scorpio.rag.parent-enabled=false）
# 2. 开启父子展开
# 3. 关闭重排对比（scorpio.rag.rerank-threshold 调整 / rerankTopN 变化）
# 每轮运行 rag-eval，对比报告中的 Recall@K 与事实命中率
```

## 运行步骤

前置条件：Elasticsearch（9200）已启动且 `rag_chunks` 已导入评测文档；e2e/all 模式
另需 rag-pipeline（8100）、Ollama（11434，向量模型与入库一致）在线。

```bash
cd scorpio-ai/scorpio-advanced-rag

# 1. 导入评测文档（rag-pipeline）
curl -X POST http://localhost:8100/advanced-rag/documents/import-samples

# 2. 运行评测（默认 all 模式）
mvn -pl rag-eval spring-boot:run

# 3. 查看报告
# 报告写入 ./eval-reports/eval-report-<时间戳>.md，控制台同时输出摘要
```

模式与参数通过 `src/main/resources/application.yaml` 的 `scorpio.eval.*` 调整：
`mode`（retrieval/e2e/all）、`top-ks`、`index-name`、`pipeline-base-url` 等。

## 输出示例

```markdown
## 一、检索层指标
| topK | Recall@K | MRR | nDCG@K | 关键词命中率 |
|---:|---:|---:|---:|---:|
| 5 | 90.0% | 0.850 | 0.912 | 90.0% |

## 二、端到端指标
| 指标 | 值 |
|---|---|
| 事实命中率 | 90.0% |
| 引用正确率 | 90.0% |
| 拒答率 | 0.0% |
```

## 模块结构

```
retrieval/  RetrievalEvaluator（三路简化召回+RRF）、OllamaClient（HTTP embedding）
endtoend/   EndToEndEvaluator（POST /ask，解析答案与引用）
metric/     MetricCalculator（Recall@K/MRR/nDCG/关键词/事实命中）
dataset/    EvalCase、DatasetLoader（classpath:datasets/*.json）
report/     MarkdownReportWriter（控制台摘要 + Markdown 报告文件）
util/       CjkTokenizer（与 pipeline/ingestion 同步维护）
```
