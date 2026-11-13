package com.zhoubyte.rag.eval;

import com.zhoubyte.rag.eval.config.EvalProperties;
import com.zhoubyte.rag.eval.dataset.DatasetLoader;
import com.zhoubyte.rag.eval.dataset.EvalCase;
import com.zhoubyte.rag.eval.endtoend.EndToEndEvaluator;
import com.zhoubyte.rag.eval.metric.MetricCalculator;
import com.zhoubyte.rag.eval.retrieval.RetrievalEvaluator;
import com.zhoubyte.rag.eval.report.MarkdownReportWriter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 评测入口：加载评测集 → 检索层（直查 ES）与/或端到端（调 /ask）评测 → 输出 Markdown 报告。
 *
 * <p>模式由 scorpio.eval.mode 控制：retrieval（仅检索层）/ e2e（仅端到端）/ all。</p>
 */
@Component
public class RagEvalRunner implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RagEvalRunner.class);

    private final EvalProperties properties;
    private final DatasetLoader datasetLoader;
    private final RetrievalEvaluator retrievalEvaluator;
    private final EndToEndEvaluator endToEndEvaluator;
    private final MarkdownReportWriter reportWriter;

    public RagEvalRunner(EvalProperties properties, DatasetLoader datasetLoader,
                         RetrievalEvaluator retrievalEvaluator, EndToEndEvaluator endToEndEvaluator,
                         MarkdownReportWriter reportWriter) {
        this.properties = properties;
        this.datasetLoader = datasetLoader;
        this.retrievalEvaluator = retrievalEvaluator;
        this.endToEndEvaluator = endToEndEvaluator;
        this.reportWriter = reportWriter;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        List<EvalCase> cases = datasetLoader.load();
        if (cases.isEmpty()) {
            log.warn("评测集为空（{}），退出评测", properties.datasetLocation());
            return;
        }
        String mode = properties.mode().toLowerCase();
        boolean runRetrieval = mode.equals("retrieval") || mode.equals("all");
        boolean runE2e = mode.equals("e2e") || mode.equals("all");

        // 期望文档解析：expectedDocIds + expectedTitles → docId 集合
        Map<EvalCase, Set<String>> expectedDocIds = new LinkedHashMap<>();
        for (EvalCase evalCase : cases) {
            expectedDocIds.put(evalCase, Set.copyOf(retrievalEvaluator.resolveExpectedDocIds(evalCase)));
        }

        // 检索层：一次检索（取最大 K），各 K 值切片计算指标
        List<MarkdownReportWriter.TopKRow> topKRows = new ArrayList<>();
        List<RetrievalEvaluator.RetrievalResult> detailResults = null;
        int detailTopK = properties.topKs().stream().mapToInt(Integer::intValue).max().orElse(10);
        if (runRetrieval) {
            detailResults = new ArrayList<>();
            for (EvalCase evalCase : cases) {
                detailResults.add(retrievalEvaluator.retrieve(evalCase.question(), detailTopK));
            }
            for (int topK : properties.topKs()) {
                double recallSum = 0;
                double mrrSum = 0;
                double ndcgSum = 0;
                int keywordHits = 0;
                for (int i = 0; i < cases.size(); i++) {
                    EvalCase evalCase = cases.get(i);
                    RetrievalEvaluator.RetrievalResult result = slice(detailResults.get(i), topK);
                    Set<String> expected = expectedDocIds.get(evalCase);
                    recallSum += MetricCalculator.recallAtK(result.rankedDocIds(), expected, topK);
                    mrrSum += MetricCalculator.mrr(result.rankedDocIds(), expected);
                    ndcgSum += MetricCalculator.ndcgAtK(result.rankedDocIds(), expected, topK);
                    if (MetricCalculator.keywordsHit(evalCase, result.rankedContents())) {
                        keywordHits++;
                    }
                }
                int n = cases.size();
                topKRows.add(new MarkdownReportWriter.TopKRow(topK, recallSum / n, mrrSum / n,
                        ndcgSum / n, (double) keywordHits / n));
            }
        }

        // 端到端
        MarkdownReportWriter.E2eSummary e2e = null;
        List<EndToEndEvaluator.E2eCaseResult> e2eResults = null;
        if (runE2e) {
            e2eResults = endToEndEvaluator.evaluateAll(cases, expectedDocIds::get);
            double factSum = 0;
            int citationHits = 0;
            int refused = 0;
            for (EndToEndEvaluator.E2eCaseResult result : e2eResults) {
                factSum += result.factHitRate();
                if (result.citationCorrect()) {
                    citationHits++;
                }
                if (result.refused()) {
                    refused++;
                }
            }
            int n = e2eResults.size();
            e2e = n == 0 ? null : new MarkdownReportWriter.E2eSummary(factSum / n,
                    (double) citationHits / n, (double) refused / n, "");
        }

        // 逐 case 明细（检索层用最大 K 的结果；端到端结果若存在则补充）
        List<MarkdownReportWriter.CaseRow> caseRows = new ArrayList<>();
        for (int i = 0; i < cases.size(); i++) {
            EvalCase evalCase = cases.get(i);
            String recall = "-";
            String mrr = "-";
            if (detailResults != null) {
                RetrievalEvaluator.RetrievalResult result = detailResults.get(i);
                Set<String> expected = expectedDocIds.get(evalCase);
                recall = String.format("%.2f", MetricCalculator.recallAtK(result.rankedDocIds(), expected, detailTopK));
                mrr = String.format("%.2f", MetricCalculator.mrr(result.rankedDocIds(), expected));
            }
            String factHit = "-";
            String citationHit = "-";
            if (e2eResults != null) {
                EndToEndEvaluator.E2eCaseResult result = e2eResults.get(i);
                factHit = result.error() == null || result.error().isEmpty()
                        ? String.format("%.0f%%", result.factHitRate() * 100) : "失败";
                citationHit = result.citationCorrect() ? "是" : "否";
            }
            caseRows.add(new MarkdownReportWriter.CaseRow(i + 1, evalCase.question(), recall, mrr,
                    factHit, citationHit, evalCase.note()));
        }

        MarkdownReportWriter.EvalReport report = new MarkdownReportWriter.EvalReport(
                properties.indexName(), properties.datasetLocation(), cases.size(), mode,
                topKRows, e2e, caseRows);
        Path reportFile = reportWriter.write(report);
        log.info("评测完成，报告已写入：{}", reportFile);
        log.info("评测摘要：\n{}", reportWriter.render(report));
    }

    private RetrievalEvaluator.RetrievalResult slice(RetrievalEvaluator.RetrievalResult result, int topK) {
        int end = Math.min(topK, result.rankedDocIds().size());
        return new RetrievalEvaluator.RetrievalResult(
                result.rankedDocIds().subList(0, end),
                result.rankedChunkIds().subList(0, end),
                result.rankedContents().subList(0, end));
    }
}
