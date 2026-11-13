package com.zhoubyte.rag.eval;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * RAG 检索评测应用（非 Web）：加载评测集 → 检索层/端到端评测 → 输出 Markdown 报告。
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class RagEvalApplication {

    public static void main(String[] args) {
        SpringApplication.run(RagEvalApplication.class, args);
    }
}
