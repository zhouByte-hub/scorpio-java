package com.zhoubyte.rag.eval.dataset;

import java.util.List;

/**
 * 评测用例。
 *
 * <p>期望文档支持两种定位方式：expectedDocIds（精确 docId，docId 为随机 UUID 时
 * 不实用）与 expectedTitles（按文档标题解析，运行时通过 ES match 查询解析为 docId），
 * 两者可混用。</p>
 *
 * @param question         评测问题
 * @param expectedDocIds   期望命中的文档 ID 列表（可选）
 * @param expectedTitles   期望命中的文档标题列表（运行时解析为 docId）
 * @param expectedKeywords 期望出现在 topK chunk 原文中的关键词（全部命中才算命中）
 * @param expectedFacts    期望出现在答案中的关键事实（子串匹配，用于端到端事实命中率）
 * @param note             备注（如出处章节）
 */
public record EvalCase(String question, List<String> expectedDocIds, List<String> expectedTitles,
                       List<String> expectedKeywords, List<String> expectedFacts, String note) {

    public EvalCase {
        expectedDocIds = expectedDocIds == null ? List.of() : expectedDocIds;
        expectedTitles = expectedTitles == null ? List.of() : expectedTitles;
        expectedKeywords = expectedKeywords == null ? List.of() : expectedKeywords;
        expectedFacts = expectedFacts == null ? List.of() : expectedFacts;
        note = note == null ? "" : note;
    }
}
