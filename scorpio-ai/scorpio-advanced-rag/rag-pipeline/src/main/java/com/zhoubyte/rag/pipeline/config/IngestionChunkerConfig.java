package com.zhoubyte.rag.pipeline.config;

import com.zhoubyte.rag.ingestion.chunk.ParentAggregator;
import com.zhoubyte.rag.ingestion.chunk.SemanticSplitter;
import com.zhoubyte.rag.ingestion.chunk.StructureAwareChunker;
import com.zhoubyte.rag.ingestion.config.RagIngestionProperties;
import com.zhoubyte.rag.ingestion.parser.MarkdownParser;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/**
 * 分块器装配：跨模块复用 rag-ingestion 的结构感知分块能力。
 *
 * <p>只导入分块相关的三个无副作用 bean 与 {@link RagIngestionProperties} 配置，
 * 不引入 rag-ingestion 的 ES 装配、ChatClient、ensureIndexRunner 等组件，
 * 避免与 pipeline 自身的 Spring 上下文冲突。</p>
 */
@Configuration
@Import({StructureAwareChunker.class, SemanticSplitter.class, ParentAggregator.class, MarkdownParser.class})
@EnableConfigurationProperties(RagIngestionProperties.class)
public class IngestionChunkerConfig {
}
