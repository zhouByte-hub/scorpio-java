package com.zhoubyte.rag.ingestion.chunk;

import com.zhoubyte.rag.ingestion.block.Block;
import com.zhoubyte.rag.ingestion.block.BlockType;
import com.zhoubyte.rag.ingestion.block.ParsedDocument;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 父块聚合器（small-to-big 的"大"侧）。
 *
 * <p>子块（几百字）适合精确召回，但单独作为上下文信息量不足。
 * 本组件把相邻的同章节内容块聚合为更大的父块（默认约 1200 字）：
 * 子块携带 parentChunkId 用于召回，命中后向上取父块送给 LLM 生成。</p>
 *
 * <p>聚合规则：按章节路径分组，同章节内贪心打包至 parentSize；
 * 本身不小于 parentSize 的块（如超大表格）独立成父块。</p>
 */
@Component
public class ParentAggregator {

    /**
     * 聚合父块。
     *
     * @param document   解析后的文档
     * @param parentSize 父块目标长度（字符）
     */
    public List<ParentBlock> aggregate(ParsedDocument document, int parentSize) {
        List<ParentBlock> parents = new ArrayList<>();
        Deque<int[]> titleStack = new ArrayDeque<>(); // [level, titleIndex]
        List<String> titles = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        String currentSection = null;
        Integer currentPage = null;

        for (Block block : document.blocks()) {
            if (block.type() == BlockType.TITLE) {
                while (!titleStack.isEmpty() && titleStack.peek()[0] >= block.level()) {
                    titleStack.pop();
                }
                titles.add(block.text());
                titleStack.push(new int[]{block.level(), titles.size() - 1});
                continue;
            }
            String text = block.text().trim();
            if (text.isEmpty()) {
                continue;
            }
            String sectionPath = sectionPath(titleStack, titles);

            if (text.length() >= parentSize) {
                // 超大块（如长表格）独立成父块，保证语义完整
                flushParent(parents, current, currentSection, currentPage);
                parents.add(new ParentBlock(sectionPath, text, block.page()));
                currentSection = null;
                currentPage = null;
                continue;
            }
            if (current.length() > 0 && (!sectionPath.equals(currentSection)
                    || current.length() + text.length() + 1 > parentSize)) {
                flushParent(parents, current, currentSection, currentPage);
                currentSection = null;
            }
            if (current.isEmpty()) {
                currentSection = sectionPath;
                currentPage = block.page();
            }
            if (!current.isEmpty()) {
                current.append('\n');
            }
            current.append(text);
        }
        flushParent(parents, current, currentSection, currentPage);
        return parents;
    }

    private void flushParent(List<ParentBlock> parents, StringBuilder current,
                             String sectionPath, Integer page) {
        if (!current.isEmpty()) {
            parents.add(new ParentBlock(sectionPath, current.toString(), page));
            current.setLength(0);
        }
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

    /**
     * 父块：子块召回命中后向上返回的完整语义单元。
     *
     * @param sectionPath 所属章节路径（可能为空，文档开头无标题时）
     * @param text        父块正文（不含章节路径前缀，前缀在入库时添加）
     * @param page        首个内容块所在页码
     */
    public record ParentBlock(String sectionPath, String text, Integer page) {
    }
}
