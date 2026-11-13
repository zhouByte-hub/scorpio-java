package com.zhoubyte.rag.eval.endtoend;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zhoubyte.rag.eval.config.EvalProperties;
import com.zhoubyte.rag.eval.dataset.EvalCase;
import com.zhoubyte.rag.eval.metric.MetricCalculator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 端到端评测器：调用 rag-pipeline 的 /ask 接口，计算答案事实命中率、引用正确率与拒答率。
 */
@Component
public class EndToEndEvaluator {

    private static final Logger log = LoggerFactory.getLogger(EndToEndEvaluator.class);

    private final EvalProperties properties;
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();
    private final ObjectMapper objectMapper = new ObjectMapper();

    public EndToEndEvaluator(EvalProperties properties) {
        this.properties = properties;
    }

    /**
     * 单个 case 的端到端结果。
     */
    public record E2eCaseResult(String question, String answer, boolean refused,
                                double factHitRate, boolean citationCorrect, String error) {
    }

    /**
     * /ask 响应投影（只取评测需要的字段）。
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    record AskResponse(String answer, Boolean refused, List<CitationDto> citations) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record CitationDto(String docId, String title) {
    }

    /**
     * 逐 case 调用 /ask。expectedDocIds 为运行时解析后的期望文档集合。
     */
    public List<E2eCaseResult> evaluateAll(List<EvalCase> cases, java.util.function.Function<EvalCase, Set<String>> expectedResolver) {
        List<E2eCaseResult> results = new ArrayList<>();
        for (EvalCase evalCase : cases) {
            results.add(evaluate(evalCase, expectedResolver.apply(evalCase)));
        }
        return results;
    }

    private E2eCaseResult evaluate(EvalCase evalCase, Set<String> expectedDocIds) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.pipelineBaseUrl() + "/ask"))
                    .header("Content-Type", "application/json")
                    .timeout(Duration.ofSeconds(180))
                    .POST(HttpRequest.BodyPublishers.ofString(
                            objectMapper.writeValueAsString(new AskRequest(evalCase.question()))))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                return new E2eCaseResult(evalCase.question(), "", false, 0, false,
                        "HTTP " + response.statusCode());
            }
            AskResponse answer = objectMapper.readValue(response.body(), AskResponse.class);
            String text = answer.answer() == null ? "" : answer.answer();
            boolean refused = Boolean.TRUE.equals(answer.refused());
            double factRate = refused ? 0 : MetricCalculator.factHitRate(evalCase, text);
            boolean citationOk = !refused && answer.citations() != null && answer.citations().stream()
                    .anyMatch(c -> c.docId() != null && expectedDocIds.contains(c.docId()));
            return new E2eCaseResult(evalCase.question(), text, refused, factRate, citationOk, "");
        } catch (IOException e) {
            log.warn("/ask 调用失败：{}", e.getMessage());
            return new E2eCaseResult(evalCase.question(), "", false, 0, false, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new E2eCaseResult(evalCase.question(), "", false, 0, false, "调用被中断");
        }
    }

    private record AskRequest(String query) {
    }
}
