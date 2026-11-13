package com.zhoubyte.rag.ingestion.chunk;

import com.zhoubyte.rag.ingestion.block.Block;
import com.zhoubyte.rag.ingestion.block.BlockType;
import com.zhoubyte.rag.ingestion.block.ParsedDocument;
import com.zhoubyte.rag.ingestion.config.RagIngestionProperties;
import com.zhoubyte.rag.ingestion.util.MarkdownTables;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 结构感知分块器。
 *
 * <p>与朴素的滑动窗口切分相比，本实现针对"文档有结构"这一事实做四件事：
 * <ol>
 *   <li>标题树：TITLE 块维护章节栈，每个 chunk 头部前置"章节路径"，让短 chunk
 *       自带上下文（"住宿标准"单独一句话毫无信息量，但"差旅制度 > 第三章 > 住宿标准"就有）；</li>
 *   <li>表格整块：TABLE 块优先整表一个 chunk；超长表格按数据行分组切分并重复表头，
 *       保证任何一块都自带列名语义（报销标准、参数表被切碎后任何一路召回都拼不回完整语义）；</li>
 *   <li>图片独立块：IMAGE 块（VLM 描述）独立成 chunk，不与正文混淆；</li>
 *   <li>句子边界切分：超长 TEXT 块先按段落贪心打包，段落超限时按句末标点切句再打包，
 *       单句仍超长才滑动窗口切分（带 overlap），保证句子尽量不被拦腰切断。</li>
 * </ol>
 * 另支持可选的语义分块策略（{@link SemanticSplitter}），由 {@link ChunkOptions#semantic()} 开启。</p>
 */
@Component
public class StructureAwareChunker {

    private final RagIngestionProperties properties;
    private final SemanticSplitter semanticSplitter;

    public StructureAwareChunker(RagIngestionProperties properties, SemanticSplitter semanticSplitter) {
        this.properties = properties;
        this.semanticSplitter = semanticSplitter;
    }

    /**
     * 分块参数。rag-pipeline 复用本分块器时可按导入请求覆盖 chunkSize/overlap。
     *
     * @param chunkSize     TEXT 块目标长度（字符）
     * @param overlap       相邻块重叠字符数
     * @param maxTableChars 表格块最大字符数，超出按行组切分
     * @param semantic      是否启用语义分块（超长 TEXT 块按 embedding 相似度找切分点）
     */
    public record ChunkOptions(int chunkSize, int overlap, int maxTableChars, boolean semantic) {
    }

    /**
     * 按全局配置分块。
     */
    public List<ChunkResult> chunk(ParsedDocument document) {
        return chunk(document, new ChunkOptions(properties.chunkSize(), properties.overlap(),
                properties.maxTableChars(), properties.semanticChunking()));
    }

    /**
     * 按显式参数分块。
     */
    public List<ChunkResult> chunk(ParsedDocument document, ChunkOptions options) {
        List<ChunkResult> results = new ArrayList<>();
        Deque<int[]> titleStack = new ArrayDeque<>(); // [level, titleIndex]
        List<String> titles = new ArrayList<>();
        int position = 0;

        for (Block block : document.blocks()) {
            if (block.type() == BlockType.TITLE) {
                while (!titleStack.isEmpty() && titleStack.peek()[0] >= block.level()) {
                    titleStack.pop();
                }
                titles.add(block.text());
                titleStack.push(new int[]{block.level(), titles.size() - 1});
                continue;
            }
            String sectionPath = sectionPath(titleStack, titles);
            position++;
            switch (block.type()) {
                case TABLE -> addTableChunks(results, block, sectionPath, position, options);
                case IMAGE -> results.add(new ChunkResult(sectionPrefix(sectionPath) + block.text(),
                        BlockType.IMAGE.name(), sectionPath, block.page(), position));
                default -> {
                    String text = block.text().trim();
                    if (text.isEmpty()) {
                        position--;
                        continue;
                    }
                    for (String piece : splitBlockText(text, options)) {
                        results.add(new ChunkResult(sectionPrefix(sectionPath) + piece,
                                BlockType.TEXT.name(), sectionPath, block.page(), position));
                    }
                }
            }
        }
        return results;
    }

    /**
     * 表格分块：未超限整表一块；超限先尝试按行组切分（重复表头），失败再回退整块截断。
     */
    private void addTableChunks(List<ChunkResult> results, Block block, String sectionPath,
                                int position, ChunkOptions options) {
        String text = block.text();
        List<String> pieces = text.length() > options.maxTableChars()
                ? MarkdownTables.splitTable(text, options.maxTableChars())
                : List.of(text);
        if (pieces.isEmpty()) {
            // 表格结构无法解析或表头本身超限，回退整块截断
            pieces = List.of(truncate(text, options.maxTableChars()));
        }
        for (String piece : pieces) {
            results.add(new ChunkResult(sectionPrefix(sectionPath) + piece,
                    BlockType.TABLE.name(), sectionPath, block.page(), position));
        }
    }

    private List<String> splitBlockText(String text, ChunkOptions options) {
        if (text.length() <= options.chunkSize()) {
            return List.of(text);
        }
        if (options.semantic()) {
            return semanticSplitter.split(text, options.chunkSize(), options.overlap());
        }
        return splitText(text, options.chunkSize(), options.overlap());
    }

    private String sectionPath(Deque<int[]> stack, List<String> titles) {
        if (stack.isEmpty()) {
            return "";
        }
        return stack.stream()
                .map(entry -> titles.get(entry[1]))
                .reduce((a, b) -> a + " > " + b)
                .orElse("");
    }

    private String sectionPrefix(String sectionPath) {
        return sectionPath.isEmpty() ? "" : "【" + sectionPath + "】\n";
    }

    private String truncate(String text, int maxChars) {
        return text.length() <= maxChars ? text : text.substring(0, maxChars) + "\n…（表格超长已截断）";
    }

    /**
     * TEXT 块分割：不超过目标块长直接返回；否则按段落贪心打包，
     * 单段仍超限时按句子边界切分（步长 = chunkSize - overlap）。
     */
    private List<String> splitText(String text, int chunkSize, int overlap) {
        List<String> pieces = new ArrayList<>();
        if (text.length() <= chunkSize) {
            pieces.add(text);
            return pieces;
        }
        StringBuilder packed = new StringBuilder();
        for (String paragraph : text.split("\n+")) {
            if (paragraph.isBlank()) {
                continue;
            }
            if (paragraph.length() > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
                pieces.addAll(splitBySentences(paragraph, chunkSize, overlap));
                continue;
            }
            if (packed.length() + paragraph.length() + 1 > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
            }
            if (!packed.isEmpty()) {
                packed.append('\n');
            }
            packed.append(paragraph);
        }
        flushPacked(packed, pieces, chunkSize, overlap);
        return pieces;
    }

    /**
     * 超长段落句子边界切分：按句末标点切句后以句为单位贪心打包；
     * 单句仍超长才回退字符滑动窗口。
     */
    private List<String> splitBySentences(String text, int chunkSize, int overlap) {
        List<String> sentences = SemanticSplitter.splitSentences(text);
        if (sentences.isEmpty()) {
            return List.of(text);
        }
        List<String> pieces = new ArrayList<>();
        StringBuilder packed = new StringBuilder();
        for (String sentence : sentences) {
            if (sentence.length() > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
                slidingWindow(sentence, chunkSize, overlap, pieces);
                continue;
            }
            if (packed.length() + sentence.length() > chunkSize) {
                flushPacked(packed, pieces, chunkSize, overlap);
            }
            packed.append(sentence);
        }
        flushPacked(packed, pieces, chunkSize, overlap);
        return pieces;
    }

    /**
     * 字符滑动窗口：步长 = chunkSize - overlap，最后不足一步长时收尾。
     */
    private void slidingWindow(String text, int chunkSize, int overlap, List<String> pieces) {
        int step = Math.max(chunkSize - overlap, 1);
        for (int start = 0; start < text.length(); start += step) {
            pieces.add(text.substring(start, Math.min(start + chunkSize, text.length())));
            if (start + chunkSize >= text.length()) {
                break;
            }
        }
    }

    /**
     * 冲刷打包缓冲。打包结果超过 chunkSize 时溢出部分携带进下一块（保留 overlap 语义），
     * 绝不丢弃任何内容。
     */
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
}
