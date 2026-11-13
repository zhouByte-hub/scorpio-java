package com.zhoubyte.rag.eval.metric;

import com.zhoubyte.rag.eval.dataset.EvalCase;

import java.util.List;
import java.util.Set;

/**
 * 指标计算器（公式定义见 rag-eval/README.md）。
 */
public final class MetricCalculator {

    private MetricCalculator() {
    }

    /**
     * Recall@K：topK 命中的期望文档数 / 期望文档总数。
     */
    public static double recallAtK(List<String> rankedDocIds, Set<String> expectedDocIds, int k) {
        if (expectedDocIds.isEmpty()) {
            return 0;
        }
        Set<String> topK = topKSet(rankedDocIds, k);
        return (double) expectedDocIds.stream().filter(topK::contains).count() / expectedDocIds.size();
    }

    /**
     * MRR：首个相关文档排名倒数的均值（单个 case 即其倒数）。
     */
    public static double mrr(List<String> rankedDocIds, Set<String> expectedDocIds) {
        for (int i = 0; i < rankedDocIds.size(); i++) {
            if (expectedDocIds.contains(rankedDocIds.get(i))) {
                return 1.0 / (i + 1);
            }
        }
        return 0;
    }

    /**
     * nDCG@K：二值相关增益的 DCG 除以理想 DCG。
     */
    public static double ndcgAtK(List<String> rankedDocIds, Set<String> expectedDocIds, int k) {
        if (expectedDocIds.isEmpty()) {
            return 0;
        }
        double dcg = 0;
        for (int i = 0; i < Math.min(k, rankedDocIds.size()); i++) {
            if (expectedDocIds.contains(rankedDocIds.get(i))) {
                dcg += 1.0 / (Math.log(i + 2) / Math.log(2));
            }
        }
        double idealCount = Math.min(expectedDocIds.size(), k);
        double idcg = 0;
        for (int i = 0; i < idealCount; i++) {
            idcg += 1.0 / (Math.log(i + 2) / Math.log(2));
        }
        return idcg == 0 ? 0 : dcg / idcg;
    }

    /**
     * 关键词命中：全部 expectedKeywords 都出现在 topK chunk 原文中。
     */
    public static boolean keywordsHit(EvalCase evalCase, List<String> chunkContents) {
        if (evalCase.expectedKeywords().isEmpty()) {
            return true;
        }
        String joined = String.join("\n", chunkContents);
        return evalCase.expectedKeywords().stream().allMatch(joined::contains);
    }

    /**
     * 单个 case 的事实命中率：answer 包含 expectedFacts 子串的比例。
     */
    public static double factHitRate(EvalCase evalCase, String answer) {
        if (evalCase.expectedFacts().isEmpty()) {
            return 1;
        }
        long hits = evalCase.expectedFacts().stream()
                .filter(fact -> answer != null && answer.contains(fact))
                .count();
        return (double) hits / evalCase.expectedFacts().size();
    }

    private static Set<String> topKSet(List<String> rankedDocIds, int k) {
        return Set.copyOf(rankedDocIds.subList(0, Math.min(k, rankedDocIds.size())));
    }
}
