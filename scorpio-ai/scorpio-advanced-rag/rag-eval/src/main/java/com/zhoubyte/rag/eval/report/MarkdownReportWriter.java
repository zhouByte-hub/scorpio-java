package com.zhoubyte.rag.eval.report;

import org.springframework.stereotype.Component;

import com.zhoubyte.rag.eval.config.EvalProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Markdown 评测报告生成器：控制台摘要 + 报告文件（{outputDir}/eval-report-yyyyMMdd-HHmmss.md）。
 */
@Component
public class MarkdownReportWriter {

    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    private final EvalProperties properties;

    public MarkdownReportWriter(EvalProperties properties) {
        this.properties = properties;
    }

    /**
     * 检索层指标行。
     */
    public record TopKRow(int topK, double recall, double mrr, double ndcg, double keywordHitRate) {
    }

    /**
     * 端到端汇总。
     */
    public record E2eSummary(Double factHitRate, Double citationCorrectRate, Double refusedRate, String error) {
    }

    /**
     * 逐 case 明细行。
     */
    public record CaseRow(int no, String question, String recall, String mrr, String factHit,
                          String citationHit, String note) {
    }

    /**
     * 报告数据。
     */
    public record EvalReport(String indexName, String datasetLocation, int caseCount, String mode,
                             List<TopKRow> topKRows, E2eSummary e2e, List<CaseRow> caseRows) {
    }

    /**
     * 渲染 Markdown 并写文件，返回报告路径。
     */
    public Path write(EvalReport report) throws IOException {
        String markdown = render(report);
        Path dir = Path.of(properties.outputDir()).toAbsolutePath().normalize();
        Files.createDirectories(dir);
        Path file = dir.resolve("eval-report-" + LocalDateTime.now().format(TS) + ".md");
        Files.writeString(file, markdown, StandardCharsets.UTF_8);
        return file;
    }

    /**
     * 渲染 Markdown 文本（供控制台摘要复用）。
     */
    public String render(EvalReport report) {
        StringBuilder sb = new StringBuilder();
        sb.append("# RAG 检索评测报告\n\n");
        sb.append("- 时间：").append(LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"))).append('\n');
        sb.append("- 索引：").append(report.indexName()).append('\n');
        sb.append("- 评测集：").append(report.caseCount()).append(" 条（").append(report.datasetLocation()).append("）\n");
        sb.append("- 模式：").append(report.mode()).append("\n\n");

        if (!report.topKRows().isEmpty()) {
            sb.append("## 一、检索层指标\n\n");
            sb.append("| topK | Recall@K | MRR | nDCG@K | 关键词命中率 |\n");
            sb.append("|---:|---:|---:|---:|---:|\n");
            for (TopKRow row : report.topKRows()) {
                sb.append("| ").append(row.topK())
                        .append(" | ").append(pct(row.recall()))
                        .append(" | ").append(fmt(row.mrr()))
                        .append(" | ").append(fmt(row.ndcg()))
                        .append(" | ").append(pct(row.keywordHitRate()))
                        .append(" |\n");
            }
            sb.append("\n> 指标定义见 rag-eval/README.md。关键词命中率按 topK 内全部 expectedKeywords 命中计。\n\n");
        }

        if (report.e2e() != null) {
            sb.append("## 二、端到端指标（调 ").append("POST {pipeline}/ask").append("）\n\n");
            E2eSummary e2e = report.e2e();
            if (e2e.error() != null && !e2e.error().isEmpty()) {
                sb.append("> 端到端评测未执行成功：").append(e2e.error()).append("\n\n");
            } else {
                sb.append("| 指标 | 值 |\n|---|---|\n");
                sb.append("| 事实命中率 | ").append(pct(e2e.factHitRate())).append(" |\n");
                sb.append("| 引用正确率 | ").append(pct(e2e.citationCorrectRate())).append(" |\n");
                sb.append("| 拒答率 | ").append(pct(e2e.refusedRate())).append(" |\n\n");
            }
        }

        if (!report.caseRows().isEmpty()) {
            sb.append("## 三、逐 Case 明细\n\n");
            sb.append("| # | 问题 | Recall | MRR | 事实命中 | 引用正确 | 备注 |\n");
            sb.append("|---:|---|---:|---:|---|---|---|\n");
            for (CaseRow row : report.caseRows()) {
                sb.append("| ").append(row.no())
                        .append(" | ").append(escape(row.question()))
                        .append(" | ").append(row.recall())
                        .append(" | ").append(row.mrr())
                        .append(" | ").append(row.factHit())
                        .append(" | ").append(row.citationHit())
                        .append(" | ").append(escape(row.note()))
                        .append(" |\n");
            }
        }
        return sb.toString();
    }

    private String pct(Double value) {
        return value == null ? "-" : String.format("%.1f%%", value * 100);
    }

    private String fmt(double value) {
        return String.format("%.3f", value);
    }

    private String escape(String text) {
        return text == null ? "" : text.replace("|", "\\|").replace("\n", " ");
    }
}
