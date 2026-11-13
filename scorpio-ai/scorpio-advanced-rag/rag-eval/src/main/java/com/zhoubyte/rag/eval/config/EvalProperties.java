package com.zhoubyte.rag.eval.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.util.List;

/**
 * 评测可调参数，见 application.yaml 中 scorpio.eval.* 配置。
 *
 * @param pipelineBaseUrl rag-pipeline 服务地址（端到端评测调用 {base}/ask）
 * @param indexName       被评测的 Elasticsearch 索引名
 * @param ollamaBaseUrl   Ollama 服务地址（稠密召回通道需要）
 * @param embeddingModel  稠密向量模型名（须与入库时一致）
 * @param datasetLocation 评测集目录（classpath: 前缀）
 * @param mode            评测模式：retrieval（仅检索层）/ e2e（仅端到端）/ all
 * @param outputDir       Markdown 报告输出目录
 * @param topKs           检索层指标计算的 K 值列表
 * @param channelTopK     每路召回通道取回的候选数
 * @param rrfK            RRF 倒数排名融合常数（须与 pipeline 配置一致）
 * @param es              Elasticsearch 连接配置
 */
@ConfigurationProperties(prefix = "scorpio.eval")
public record EvalProperties(
        @DefaultValue("http://localhost:8100/advanced-rag") String pipelineBaseUrl,
        @DefaultValue("rag_chunks") String indexName,
        @DefaultValue("http://localhost:11434") String ollamaBaseUrl,
        @DefaultValue("nomic-embed-text") String embeddingModel,
        @DefaultValue("classpath:datasets/") String datasetLocation,
        @DefaultValue("all") String mode,
        @DefaultValue("./eval-reports") String outputDir,
        @DefaultValue("5,10,20") List<Integer> topKs,
        @DefaultValue("20") int channelTopK,
        @DefaultValue("60") int rrfK,
        @DefaultValue Es es) {

    /**
     * Elasticsearch 连接配置。
     */
    public record Es(@DefaultValue("localhost") String host, @DefaultValue("9200") int port) {
    }
}
