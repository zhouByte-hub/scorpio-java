package com.zhoubyte.rag.ingestion.util;

import java.util.ArrayList;
import java.util.List;

/**
 * 二维数据转 Markdown 表格的工具（Word/Excel/PPT/HTML 表格的统一落地方言）。
 */
public final class MarkdownTables {

    private MarkdownTables() {
    }

    /**
     * 超长表格按数据行分组切分，每组重复表头与分隔行，保证任何一块都自带列名语义。
     *
     * <p>单行数据超过 maxChars 时该行独立成组（无法再切，宁超限不丢数据）。</p>
     *
     * @param markdown Markdown 表格文本
     * @param maxChars 单组最大字符数（含重复表头）
     * @return 分组后的表格文本列表；表格结构无法识别或表头本身超限时返回空列表，由调用方回退截断
     */
    public static List<String> splitTable(String markdown, int maxChars) {
        List<String> lines = markdown.lines().map(String::trim).toList();
        if (lines.size() < 3 || !isTableRow(lines.get(0)) || !isSeparatorRow(lines.get(1))) {
            return List.of();
        }
        String header = lines.get(0);
        String separator = lines.get(1);
        int headerLength = header.length() + separator.length() + 2;
        if (headerLength >= maxChars) {
            return List.of();
        }
        List<String> groups = new ArrayList<>();
        StringBuilder current = new StringBuilder(header).append('\n').append(separator);
        int currentLength = headerLength;
        for (int i = 2; i < lines.size(); i++) {
            String row = lines.get(i);
            if (!isTableRow(row)) {
                continue;
            }
            if (currentLength + row.length() + 1 > maxChars) {
                groups.add(current.toString());
                current = new StringBuilder(header).append('\n').append(separator);
                currentLength = headerLength;
            }
            current.append('\n').append(row);
            currentLength += row.length() + 1;
        }
        if (currentLength > headerLength) {
            groups.add(current.toString());
        }
        return groups;
    }

    private static boolean isTableRow(String line) {
        return line.startsWith("|") && line.endsWith("|") && line.length() >= 2;
    }

    private static boolean isSeparatorRow(String line) {
        return isTableRow(line) && line.replace("|", "")
                .replace("-", "").replace(":", "").replace(" ", "").isEmpty();
    }

    /**
     * 转为 Markdown 表格文本。
     *
     * @param headers 表头（第一行）
     * @param rows    数据行，可为空
     */
    public static String toMarkdown(List<String> headers, List<List<String>> rows) {
        StringBuilder sb = new StringBuilder();
        sb.append("| ");
        sb.append(String.join(" | ", escapeAll(headers)));
        sb.append(" |\n");
        sb.append("| ");
        sb.append(" | ".repeat(Math.max(headers.size(), 1)));
        sb.append(" |\n");
        for (List<String> row : rows) {
            sb.append("| ");
            sb.append(String.join(" | ", escapeAll(row)));
            sb.append(" |\n");
        }
        return sb.toString().stripTrailing();
    }

    private static List<String> escapeAll(List<String> cells) {
        return cells.stream().map(c -> c == null ? "" : c.replace("|", "\\|").replace("\n", " ")).toList();
    }
}
