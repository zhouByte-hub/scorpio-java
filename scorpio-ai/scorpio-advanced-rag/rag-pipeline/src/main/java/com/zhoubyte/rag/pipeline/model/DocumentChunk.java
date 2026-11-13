package com.zhoubyte.rag.pipeline.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.Map;

/**
 * ES 索引文档（rag_chunks）：一个 chunk 即一条可溯源的检索单元。
 *
 * <p>small-to-big 父子分块：PARENT 父块不分配 seq、不参与三路召回，仅作子块命中后的
 * 上下文展开单元；子块通过 parentChunkId 指向所属父块。旧数据两字段为 null，
 * 检索端自动回退为子块直用。</p>
 *
 * @param chunkId       chunk 唯一 ID（docId:index 或 docId:p{n} 形式）
 * @param seq           递增整数，RoaringBitmap 位图中的位置，同时作为 ES terms 过滤键；父块为 -1
 * @param docId         所属文档 ID
 * @param title         文档标题
 * @param content       原文内容
 * @param contentTok    分词后内容（bigram 空格拼接，whitespace 分词器 + BM25）；父块为 null
 * @param sparse        稀疏向量：词项 -> 权重（rank_features 字段）；父块为 null
 * @param embedding     稠密向量（dense_vector + knn）；父块为 null
 * @param metadata      文档元数据
 * @param page          页码
 * @param position      在文档内的顺序
 * @param blockType     块类型（TEXT/TABLE/IMAGE/PARENT），旧数据为 null
 * @param parentChunkId 所属父块 chunkId（父块自身为 null），旧数据为 null
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record DocumentChunk(
        String chunkId,
        int seq,
        String docId,
        String title,
        String content,
        String contentTok,
        Map<String, Double> sparse,
        float[] embedding,
        MetadataInfo metadata,
        int page,
        int position,
        String blockType,
        String parentChunkId) {

    /** 父块类型标记：召回通道据此排除父块。 */
    public static final String BLOCK_TYPE_PARENT = "PARENT";
}
