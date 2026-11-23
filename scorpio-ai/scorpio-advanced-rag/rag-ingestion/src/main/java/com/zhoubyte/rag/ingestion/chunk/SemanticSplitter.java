package com.zhoubyte.rag.ingestion.chunk;

import com.zhoubyte.rag.ingestion.config.RagIngestionProperties;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 【语义分块】按 embedding 相似度决定切分点（可选策略，默认关闭）。
 *
 * <p>字符数与句子边界都是"形式边界"，真正的主题边界由语义决定：
 * 把文本切句后逐句向量化，相邻句余弦相似度骤降处即主题切换点，在那里下刀。
 * 适合主题跳跃频繁、句子长短悬殊的文档；代价是入库时多一遍 embedding 计算
 * （每句一次），且切分质量依赖 embedding 模型。</p>
 *
 * <p>算法：切句 → 批量 embed → 相邻句余弦相似度序列 →
 * 切分点 = 相似度 &lt; max(均值 − dropFactor×σ, 绝对下限) →
 * 句子按切分点分组，组内贪心打包 ≤ chunkSize，超长组退化为按句打包。</p>
 */
@Component
public class SemanticSplitter {

    private static final Pattern SENTENCE_BOUNDARY = Pattern.compile("(?<=[。！？；!?;])");
    private static final int EMBED_BATCH = 16;

    private final EmbeddingModel embeddingModel;
    private final RagIngestionProperties properties;

    public SemanticSplitter(EmbeddingModel embeddingModel, RagIngestionProperties properties) {
        this.embeddingModel = embeddingModel;
        this.properties = properties;
    }

    /**
     * 语义切分：相似度骤降处为边界，组内贪心打包。
     */
    public List<String> split(String text, int chunkSize, int overlap) {
        List<String> sentences = splitSentences(text);
        if (sentences.isEmpty()) {
            return List.of(text);
        }
        // 按语义切分点分组；句数太少（<3）无法估计相似度分布时退化为纯句子打包
        List<List<String>> groups = sentences.size() >= 3
                ? groupByCutPoints(sentences, semanticCutPoints(sentences))
                : List.of(sentences);
        List<String> units = new ArrayList<>();
        for (List<String> group : groups) {
            String groupText = String.join("", group);
            if (groupText.length() > chunkSize) {
                // 组超限：退化为组内按句打包
                units.addAll(group);
            } else {
                units.add(groupText);
            }
        }
        return packUnits(units, chunkSize, overlap);
    }

    /**
     * 按句末标点切句（保留标点在句尾），供语义切分与句子边界切分共用。
     */
    public static List<String> splitSentences(String text) {
        List<String> sentences = new ArrayList<>();
        for (String sentence : SENTENCE_BOUNDARY.split(text)) {
            if (!sentence.isBlank()) {
                sentences.add(sentence.strip());
            }
        }
        return sentences;
    }

    /*
        一篇文档被切成句子后，我们问每一对相邻的句子：“你们俩聊的是不是同一件事？”这个“是不是同一件事”就是 相似度 （0 到 1 之间的分数，越接近 1 表示越像在聊同一件事）。
        现在的问题是： 分数低到多少，才算“换了话题” ？
        用两个量来动态算出这个标准：
            1. 均值(mean)：文档的句子有多连贯。
            2. 标准差(σ)：每个句子离平均值平均差多少；越小全文相似度越平稳，越大相似度存在明显的主题跳跃

        threshold = mean - (dropFactor * σ)
        dropFactor: 波动降档系数，也就是容差，[σ-10 < σ < σ+10]
     */
    private List<Integer> semanticCutPoints(List<String> sentences) {
        List<float[]> vectors = embedAll(sentences);
        List<Double> similarities = new ArrayList<>();
        for (int i = 0; i + 1 < sentences.size(); i++) {
            similarities.add(cosine(vectors.get(i), vectors.get(i + 1)));
        }
        double mean = similarities.stream().mapToDouble(Double::doubleValue).average().orElse(1.0);
        double std = Math.sqrt(similarities.stream()
                .mapToDouble(s -> (s - mean) * (s - mean))
                .average().orElse(0));
        double threshold = Math.max(mean - properties.semanticDropFactor() * std,
                properties.semanticMinSimilarity());
        List<Integer> cutPoints = new ArrayList<>();
        for (int i = 0; i < similarities.size(); i++) {
            if (similarities.get(i) < threshold) {
                cutPoints.add(i); // 在句子 i 与 i+1 之间切
            }
        }
        return cutPoints;
    }

    private List<List<String>> groupByCutPoints(List<String> sentences, List<Integer> cutPoints) {
        List<List<String>> groups = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (int i = 0; i < sentences.size(); i++) {
            current.add(sentences.get(i));
            if (cutPoints.contains(i) && i < sentences.size() - 1) {
                groups.add(current);
                current = new ArrayList<>();
            }
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }
        return groups;
    }

    /**
     * 语义组贪心打包：组间超出 chunkSize 则冲刷；单组/单句超限回退字符滑动窗口。
     */
    private List<String> packUnits(List<String> units, int chunkSize, int overlap) {
        List<String> pieces = new ArrayList<>();
        StringBuilder packed = new StringBuilder();
        for (String unit : units) {
            if (unit.length() > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
                slidingWindow(unit, chunkSize, overlap, pieces);
                continue;
            }
            if (packed.length() + unit.length() > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
            }
            packed.append(unit);
        }
        flushPacked(packed, pieces, chunkSize, overlap);
        return pieces;
    }

    private void flushPacked(StringBuilder packed, List<String> pieces, int chunkSize, int overlap) {
        if (packed.isEmpty()) {
            return;
        }
        int step = Math.max(chunkSize - overlap, 1);
        while (packed.length() > chunkSize) {
            pieces.add(packed.substring(0, chunkSize));
            packed.delete(0, step);
        }
        pieces.add(packed.toString());
        packed.setLength(0);
    }

    private void slidingWindow(String text, int chunkSize, int overlap, List<String> pieces) {
        int step = Math.max(chunkSize - overlap, 1);
        for (int start = 0; start < text.length(); start += step) {
            pieces.add(text.substring(start, Math.min(start + chunkSize, text.length())));
            if (start + chunkSize >= text.length()) {
                break;
            }
        }
    }

    private List<float[]> embedAll(List<String> sentences) {
        List<float[]> vectors = new ArrayList<>(sentences.size());
        for (int from = 0; from < sentences.size(); from += EMBED_BATCH) {
            vectors.addAll(embeddingModel.embed(sentences.subList(from, Math.min(from + EMBED_BATCH, sentences.size()))));
        }
        return vectors;
    }

    /**
     * 余弦相似度：两句向量方向的接近程度，只看夹角、与句子长短无关。
     *
     * <pre>
     *                Σ (Ai × Bi)          分子：点积，逐维相乘再求和
     * cos(θ) = ─────────────────────
     *           √(Σ Ai²) × √(Σ Bi²)      分母：两个向量各自长度的乘积
     * </pre>
     *
     * <p>取值范围 [-1, 1]：同方向（同话题）→ 1.0，垂直（无关）→ 0，
     * 方向相反 → -1（embedding 各维非负时实际到不了）。全零向量（模型异常）
     * 会导致除零得 NaN，此处防御性返回 1.0，宁可少切一刀也不污染阈值统计。</p>
     */
    private double cosine(float[] a, float[] b) {
        double dot = 0;
        double normA = 0;
        double normB = 0;
        for (int i = 0; i < a.length && i < b.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        if (normA == 0 || normB == 0) {
            return 1.0; // 退化向量视为高度相似，不产生切分点
        }
        return dot / (Math.sqrt(normA) * Math.sqrt(normB));
    }
}
