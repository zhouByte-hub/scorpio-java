package com.zhoubyte.rag.pipeline.service;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.mapping.DenseVectorSimilarity;
import co.elastic.clients.elasticsearch._types.mapping.TypeMapping;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.indices.CreateIndexRequest;
import co.elastic.clients.elasticsearch.indices.PutMappingRequest;
import com.zhoubyte.rag.ingestion.block.Block;
import com.zhoubyte.rag.ingestion.block.ParsedDocument;
import com.zhoubyte.rag.ingestion.chunk.ChunkResult;
import com.zhoubyte.rag.ingestion.chunk.ParentAggregator;
import com.zhoubyte.rag.ingestion.chunk.StructureAwareChunker;
import com.zhoubyte.rag.ingestion.config.RagIngestionProperties;
import com.zhoubyte.rag.pipeline.config.RagProperties;
import com.zhoubyte.rag.pipeline.model.DocumentChunk;
import com.zhoubyte.rag.pipeline.model.DocumentImportRequest;
import com.zhoubyte.rag.pipeline.model.MetadataInfo;
import com.zhoubyte.rag.pipeline.pipeline.preprocess.MetadataFilterResolver;
import com.zhoubyte.rag.pipeline.pipeline.recall.IdfWeighter;
import com.zhoubyte.rag.pipeline.util.CjkTokenizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 文档导入服务：父块聚合 → 结构感知子分块 → 三路索引结构构建 → 写入 ES → 登记元数据位图。
 *
 * <p>small-to-big 父子分块：</p>
 * <ul>
 *   <li>父块（PARENT，约 parentSize 字）：完整语义单元，<b>不分配 seq、不参与三路召回</b>
 *       （contentTok/sparse/embedding 为 null），仅作子块命中后的上下文展开单元；</li>
 *   <li>子块：由 {@link StructureAwareChunker} 从父块文本生成（几百字），正常分配全局唯一
 *       seq、构建三路可检索表示，并通过 parentChunkId 指向所属父块。</li>
 * </ul>
 *
 * <p>seq 是 RoaringBitmap 位图的下标，也是三路召回结果去重与 ES terms 过滤的统一主键——
 * 因此 seq 计数器初始化与递增都只针对子块，父块严禁进入。</p>
 */
@Service
public class DocumentIngestService {

    private static final Logger log = LoggerFactory.getLogger(DocumentIngestService.class);
    private static final int EMBED_BATCH = 8;

    private final ElasticsearchClient elasticsearchClient;
    private final EmbeddingModel embeddingModel;
    private final IdfWeighter idfWeighter;
    private final MetadataFilterResolver filterResolver;
    private final StructureAwareChunker structureAwareChunker;
    private final ParentAggregator parentAggregator;
    private final com.zhoubyte.rag.ingestion.parser.MarkdownParser markdownParser;
    private final RagProperties properties;
    private final RagIngestionProperties ingestionProperties;

    private AtomicLong seqCounter = new AtomicLong();

    public DocumentIngestService(ElasticsearchClient elasticsearchClient, EmbeddingModel embeddingModel,
                                 IdfWeighter idfWeighter, MetadataFilterResolver filterResolver,
                                 StructureAwareChunker structureAwareChunker,
                                 ParentAggregator parentAggregator,
                                 com.zhoubyte.rag.ingestion.parser.MarkdownParser markdownParser,
                                 RagProperties properties, RagIngestionProperties ingestionProperties) {
        this.elasticsearchClient = elasticsearchClient;
        this.embeddingModel = embeddingModel;
        this.idfWeighter = idfWeighter;
        this.filterResolver = filterResolver;
        this.structureAwareChunker = structureAwareChunker;
        this.parentAggregator = parentAggregator;
        this.markdownParser = markdownParser;
        this.properties = properties;
        this.ingestionProperties = ingestionProperties;
    }

    /**
     * 启动时确保索引存在，并以索引内现有非父块文档数初始化 seq 计数器。
     */
    @Bean
    public ApplicationRunner ensureIndexRunner() {
        return args -> {
            ensureIndex();
            SearchResponse<Void> count = elasticsearchClient.search(
                    s -> s.index(properties.indexName()).size(0)
                            .trackTotalHits(t -> t.enabled(true))
                            .query(q -> q.bool(b -> b.mustNot(mn -> mn.term(
                                    t -> t.field("blockType").value(DocumentChunk.BLOCK_TYPE_PARENT))))),
                    Void.class);
            long total = count.hits().total() == null ? 0 : count.hits().total().value();
            seqCounter = new AtomicLong(total);
            log.info("索引 {} 就绪，现有可召回 chunk 数：{}", properties.indexName(), total);
        };
    }

    /**
     * 导入单篇文档，返回生成的子块数。
     */
    public int ingest(DocumentImportRequest request) {
        String docId = "doc-" + UUID.randomUUID();
        MetadataInfo metadata = request.metadata() == null
                ? new MetadataInfo("", "public", "", "") : request.metadata();

        // ① 父块聚合：完整语义单元，只作上下文展开，不参与召回
        ParsedDocument parsed = markdownParser.fromMarkdown(request.content());
        List<ParentAggregator.ParentBlock> parents =
                parentAggregator.aggregate(parsed, properties.parentSize());

        // ② 子分块：每个父块文本经结构感知分块器切成可召回的子块
        StructureAwareChunker.ChunkOptions options = new StructureAwareChunker.ChunkOptions(
                request.chunkSize() == null ? ingestionProperties.chunkSize() : request.chunkSize(),
                request.overlap() == null ? ingestionProperties.overlap() : request.overlap(),
                ingestionProperties.maxTableChars(), false);
        List<DocumentChunk> children = new ArrayList<>();
        int parentCount = 0;
        for (ParentAggregator.ParentBlock parent : parents) {
            String parentChunkId = docId + ":p" + parentCount++;
            String parentContent = parent.sectionPath() == null || parent.sectionPath().isEmpty()
                    ? parent.text()
                    : "【" + parent.sectionPath() + "】\n" + parent.text();
            indexParent(new DocumentChunk(parentChunkId, -1, docId, request.title(),
                    parentContent, null, null, null, metadata,
                    parent.page() == null ? 0 : parent.page(), parentCount,
                    DocumentChunk.BLOCK_TYPE_PARENT, null));

            ParsedDocument parentDoc = new ParsedDocument(request.title(), parentBlocks(parent));
            for (ChunkResult cr : structureAwareChunker.chunk(parentDoc, options)) {
                long seq = seqCounter.incrementAndGet();
                children.add(new DocumentChunk(docId + ":" + children.size(), (int) seq, docId,
                        request.title(), cr.content(), CjkTokenizer.preTokenize(cr.content()),
                        null, null, metadata, cr.page() == null ? 0 : cr.page(), cr.position(),
                        cr.blockType(), parentChunkId));
            }
        }

        // ③ 子块分批向量化后写入 ES，并登记 IDF 统计与元数据位图
        for (int from = 0; from < children.size(); from += EMBED_BATCH) {
            List<DocumentChunk> batch = children.subList(from, Math.min(from + EMBED_BATCH, children.size()));
            List<String> texts = batch.stream().map(DocumentChunk::content).toList();
            List<float[]> vectors = embeddingModel.embed(texts);
            for (int i = 0; i < batch.size(); i++) {
                DocumentChunk chunk = batch.get(i);
                DocumentChunk enriched = new DocumentChunk(chunk.chunkId(), chunk.seq(), chunk.docId(),
                        chunk.title(), chunk.content(), chunk.contentTok(),
                        idfWeighter.encodeIndex(chunk.contentTok()), vectors.get(i), chunk.metadata(),
                        chunk.page(), chunk.position(), chunk.blockType(), chunk.parentChunkId());
                try {
                    elasticsearchClient.index(idx -> idx
                            .index(properties.indexName())
                            .id(enriched.chunkId())
                            .document(enriched));
                } catch (IOException e) {
                    throw new IllegalStateException("chunk 写入 ES 失败: " + enriched.chunkId(), e);
                }
                idfWeighter.onChunkIndexed(enriched.contentTok());
                filterResolver.onChunkIndexed(enriched.seq(), enriched.metadata());
            }
        }
        log.info("文档 {} 导入完成，标题：{}，父块 {} 个，子块 {} 个", docId, request.title(), parentCount, children.size());
        return children.size();
    }

    /**
     * 父块拆为 TITLE+TEXT 块流，让子块继承章节路径前缀（无章节时只有 TEXT 块）。
     */
    private List<Block> parentBlocks(ParentAggregator.ParentBlock parent) {
        List<Block> blocks = new ArrayList<>();
        if (parent.sectionPath() != null && !parent.sectionPath().isEmpty()) {
            blocks.add(Block.title(parent.sectionPath(), 1, parent.page()));
        }
        blocks.add(Block.text(parent.text(), parent.page()));
        return blocks;
    }

    /**
     * 写入父块文档：不计算向量与稀疏表示，不登记 IDF 与位图（父块不可被召回）。
     */
    private void indexParent(DocumentChunk parent) {
        try {
            elasticsearchClient.index(idx -> idx
                    .index(properties.indexName())
                    .id(parent.chunkId())
                    .document(parent));
        } catch (IOException e) {
            throw new IllegalStateException("父块写入 ES 失败: " + parent.chunkId(), e);
        }
    }

    private void ensureIndex() {
        try {
            boolean exists = elasticsearchClient.indices().exists(e -> e.index(properties.indexName())).value();
            if (exists) {
                patchMapping();
                return;
            }
            TypeMapping mapping = TypeMapping.of(m -> m
                    .properties("chunkId", p -> p.keyword(k -> k))
                    .properties("seq", p -> p.integer(i -> i))
                    .properties("docId", p -> p.keyword(k -> k))
                    .properties("title", p -> p.text(t -> t))
                    .properties("content", p -> p.text(t -> t))
                    .properties("contentTok", p -> p.text(t -> t.analyzer("whitespace")))
                    .properties("sparse", p -> p.rankFeatures(r -> r))
                    .properties("embedding", p -> p.denseVector(d -> d
                            .dims(properties.embeddingDims()).index(true).similarity(DenseVectorSimilarity.Cosine)))
                    .properties("metadata", p -> p.object(o -> o
                            .properties("department", pp -> pp.keyword(k -> k))
                            .properties("level", pp -> pp.keyword(k -> k))
                            .properties("docType", pp -> pp.keyword(k -> k))
                            .properties("docDate", pp -> pp.keyword(k -> k))))
                    .properties("page", p -> p.integer(i -> i))
                    .properties("position", p -> p.integer(i -> i))
                    .properties("blockType", p -> p.keyword(k -> k))
                    .properties("parentChunkId", p -> p.keyword(k -> k)));
            elasticsearchClient.indices().create(CreateIndexRequest.of(c -> c
                    .index(properties.indexName()).mappings(mapping)));
            log.info("已创建索引 {}", properties.indexName());
        } catch (IOException e) {
            throw new IllegalStateException("创建索引失败，请确认 Elasticsearch 已启动", e);
        }
    }

    /**
     * 旧索引幂等补 blockType/parentChunkId 字段（ES 支持新增字段，无需 reindex）。
     */
    private void patchMapping() {
        try {
            PutMappingRequest request = PutMappingRequest.of(pm -> pm
                    .index(properties.indexName())
                    .properties("blockType", p -> p.keyword(k -> k))
                    .properties("parentChunkId", p -> p.keyword(k -> k)));
            elasticsearchClient.indices().putMapping(request);
            log.info("索引 {} 已补充 blockType/parentChunkId 字段", properties.indexName());
        } catch (IOException e) {
            throw new IllegalStateException("更新索引 mapping 失败", e);
        }
    }
}
