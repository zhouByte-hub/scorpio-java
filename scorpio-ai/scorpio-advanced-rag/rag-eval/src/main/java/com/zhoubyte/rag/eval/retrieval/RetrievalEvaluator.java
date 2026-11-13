package com.zhoubyte.rag.eval.retrieval;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.zhoubyte.rag.eval.config.EvalProperties;
import com.zhoubyte.rag.eval.dataset.EvalCase;
import com.zhoubyte.rag.eval.util.CjkTokenizer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 检索层评测器：直查 rag_chunks 索引，复刻 pipeline 的三路召回 + RRF 融合，取回 topK 候选。
 *
 * <p><b>简化说明（与 pipeline 的差异）</b>：稀疏通道不做 LLM 同义扩展，直接用查询 bigram
 * 词项等权检索 rank_features 字段；稠密通道通过 Ollama HTTP 接口取向量。三路融合的
 * RRF 公式与 pipeline 一致（1/(k+rank)）。<b>同步维护</b>：pipeline 召回逻辑变更时本类需同步。</p>
 */
@Component
public class RetrievalEvaluator {

    private static final Logger log = LoggerFactory.getLogger(RetrievalEvaluator.class);
    private static final String PARENT_BLOCK_TYPE = "PARENT";
    private static final int MAX_TERMS = 64;

    private final ElasticsearchClient elasticsearchClient;
    private final EvalProperties properties;
    private final OllamaClient ollamaClient;
    private final Map<String, String> titleToDocId = new ConcurrentHashMap<>();

    public RetrievalEvaluator(ElasticsearchClient elasticsearchClient, EvalProperties properties,
                              OllamaClient ollamaClient) {
        this.elasticsearchClient = elasticsearchClient;
        this.properties = properties;
        this.ollamaClient = ollamaClient;
    }

    /**
     * 检索结果（按 RRF 融合分降序）。
     */
    public record RetrievalResult(List<String> rankedDocIds, List<String> rankedChunkIds,
                                  List<String> rankedContents) {
    }

    /**
     * ES chunk 文档投影。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record EsChunk(String chunkId, String docId, String content) {
    }

    /**
     * 执行一次三路融合检索。
     */
    public RetrievalResult retrieve(String question, int topK) {
        String tokenized = CjkTokenizer.preTokenize(question);
        Map<String, Double> rrfScores = new HashMap<>();
        Map<String, EsChunk> chunks = new LinkedHashMap<>();

        addChannel(rrfScores, chunks, bm25Search(tokenized, properties.channelTopK()));
        addChannel(rrfScores, chunks, sparseSearch(tokenized, properties.channelTopK()));
        addChannel(rrfScores, chunks, denseSearch(question, properties.channelTopK()));

        List<String> rankedChunkIds = rrfScores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit(topK)
                .map(Map.Entry::getKey)
                .toList();
        List<String> rankedDocIds = new ArrayList<>();
        List<String> rankedContents = new ArrayList<>();
        for (String chunkId : rankedChunkIds) {
            EsChunk chunk = chunks.get(chunkId);
            rankedDocIds.add(chunk.docId());
            rankedContents.add(chunk.content());
        }
        return new RetrievalResult(rankedDocIds, rankedChunkIds, rankedContents);
    }

    /**
     * 把 expectedTitles 解析为 docId（按 title match 首条命中），并合并 expectedDocIds。
     */
    public List<String> resolveExpectedDocIds(EvalCase evalCase) {
        List<String> ids = new ArrayList<>(evalCase.expectedDocIds());
        for (String title : evalCase.expectedTitles()) {
            String docId = titleToDocId.computeIfAbsent(title, this::findDocIdByTitle);
            if (docId != null && !ids.contains(docId)) {
                ids.add(docId);
            }
        }
        return ids;
    }

    private String findDocIdByTitle(String title) {
        try {
            SearchResponse<EsChunk> response = elasticsearchClient.search(s -> s
                            .index(properties.indexName())
                            .size(1)
                            .query(q -> q.match(m -> m.field("title").query(title))),
                    EsChunk.class);
            String docId = response.hits().hits().isEmpty() ? null
                    : response.hits().hits().getFirst().source().docId();
            if (docId == null) {
                log.warn("评测集期望标题未在索引中找到文档：{}", title);
            }
            return docId;
        } catch (IOException e) {
            throw new IllegalStateException("按标题解析 docId 失败：" + title, e);
        }
    }

    private void addChannel(Map<String, Double> rrfScores, Map<String, EsChunk> chunks,
                            List<EsChunk> channelHits) {
        for (int i = 0; i < channelHits.size(); i++) {
            EsChunk chunk = channelHits.get(i);
            rrfScores.merge(chunk.chunkId(), 1.0 / (properties.rrfK() + i + 1), Double::sum);
            chunks.putIfAbsent(chunk.chunkId(), chunk);
        }
    }

    private List<EsChunk> bm25Search(String tokenized, int topK) {
        try {
            SearchResponse<EsChunk> response = elasticsearchClient.search(s -> s
                            .index(properties.indexName()).size(topK)
                            .query(q -> q.bool(b -> {
                                b.must(m -> m.match(match -> match
                                        .field("contentTok").query(tokenized).analyzer("whitespace")));
                                b.mustNot(mn -> mn.term(t -> t.field("blockType").value(PARENT_BLOCK_TYPE)));
                                return b;
                            })),
                    EsChunk.class);
            return toChunks(response);
        } catch (IOException e) {
            log.warn("BM25 通道检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    private List<EsChunk> sparseSearch(String tokenized, int topK) {
        List<FieldValue> termValues = CjkTokenizer.tokenize(tokenized).stream()
                .distinct()
                .limit(MAX_TERMS)
                .map(FieldValue::of)
                .toList();
        if (termValues.isEmpty()) {
            return List.of();
        }
        try {
            SearchResponse<EsChunk> response = elasticsearchClient.search(s -> s
                            .index(properties.indexName()).size(topK)
                            .query(q -> q.bool(b -> {
                                b.should(sh -> sh.terms(t -> t.field("sparse").terms(tv -> tv.value(termValues))));
                                b.minimumShouldMatch("1");
                                b.mustNot(mn -> mn.term(t -> t.field("blockType").value(PARENT_BLOCK_TYPE)));
                                return b;
                            })),
                    EsChunk.class);
            return toChunks(response);
        } catch (IOException e) {
            log.warn("稀疏通道检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    private List<EsChunk> denseSearch(String question, int topK) {
        float[] vector = ollamaClient.embed(question);
        List<Float> queryVector = new ArrayList<>(vector.length);
        for (float v : vector) {
            queryVector.add(v);
        }
        try {
            SearchResponse<EsChunk> response = elasticsearchClient.search(s -> s
                            .index(properties.indexName()).size(topK)
                            .query(q -> q.knn(knn -> {
                                knn.field("embedding")
                                        .queryVector(queryVector)
                                        .k(topK)
                                        .numCandidates(Math.max(topK * 3, 100));
                                knn.filter(qb -> qb.bool(b -> b.mustNot(mn -> mn.term(
                                        t -> t.field("blockType").value(PARENT_BLOCK_TYPE)))));
                                return knn;
                            })),
                    EsChunk.class);
            return toChunks(response);
        } catch (IOException e) {
            log.warn("稠密通道检索失败: {}", e.getMessage());
            return List.of();
        }
    }

    private List<EsChunk> toChunks(SearchResponse<EsChunk> response) {
        return response.hits().hits().stream()
                .filter(hit -> hit.source() != null)
                .map(Hit::source)
                .toList();
    }
}
