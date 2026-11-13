package com.zhoubyte.rag.eval.retrieval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhoubyte.rag.eval.config.EvalProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * Ollama embedding HTTP 客户端（评测模块不引入 Spring AI，直接调 /api/embeddings）。
 */
@Component
public class OllamaClient {

    private static final Logger log = LoggerFactory.getLogger(OllamaClient.class);

    private final EvalProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public OllamaClient(EvalProperties properties) {
        this.properties = properties;
    }

    /**
     * 文本向量化，失败时抛出 IllegalStateException（稠密通道不可用时评测应显式失败而非静默降级）。
     */
    public float[] embed(String text) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.ollamaBaseUrl() + "/api/embeddings"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(60))
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(
                            new EmbedRequest(properties.embeddingModel(), text))))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Ollama embedding 返回 " + response.statusCode()
                        + "：" + response.body());
            }
            JsonNode embedding = objectMapper.readTree(response.body()).path("embedding");
            float[] vector = new float[embedding.size()];
            for (int i = 0; i < embedding.size(); i++) {
                vector[i] = (float) embedding.get(i).asDouble();
            }
            return vector;
        } catch (IOException e) {
            throw new IllegalStateException("Ollama embedding 调用失败，请确认服务已启动："
                    + properties.ollamaBaseUrl(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Ollama embedding 调用被中断", e);
        }
    }

    private record EmbedRequest(String model, String prompt) {
    }
}
