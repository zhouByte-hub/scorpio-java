package com.zhoubyte.rag.ingestion.util;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 轻量中文分词器（与 rag-pipeline 同源）：CJK 字符切 2-gram，拉丁字母/数字切整词。
 * CJK 是 Chinese、Japanese、Korean （中日韩）三种语言的缩写，泛指这三门语言共用的表意文字——也就是“汉字”。
 * 英文、法文、德文、俄文、阿拉伯文、印地文：表音文字（字母拼写，词与词之间有空格）
 * 中文、日文（汉字混排）、韩文（汉字混排时）：表意/音节文字（没有空格）
 * 
 * 中文分词的难点是歧义和未登录词。基于词典的分词器（IK、jieba 等）遇到新词、品牌名、专业术语就可能切错，比如`-blockchain-` 之类的新造词词典里没有。而 2-gram 是 穷举式 的，把所有相邻两字组合都进索引，天然免疫这类问题。
 * 
    n	    召回	噪音	索引体积
    1-gram	最高	最大	最小
    2-gram	高	    中	    中
    3-gram	低	    小	    大  
 */
public final class CjkTokenizer {

    private CjkTokenizer() {
    }

    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isBlank()) {
            return tokens;
        }
        String input = text.toLowerCase(Locale.ROOT);
        StringBuilder cjkRun = new StringBuilder();
        StringBuilder wordRun = new StringBuilder();

        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if (isCjk(c)) {
                flushWord(wordRun, tokens);
                cjkRun.append(c);
            } else if (Character.isLetterOrDigit(c)) {
                flushCjk(cjkRun, tokens);
                wordRun.append(c);
            } else {
                flushWord(wordRun, tokens);
                flushCjk(cjkRun, tokens);
            }
        }
        flushWord(wordRun, tokens);
        flushCjk(cjkRun, tokens);
        return tokens;
    }

    public static String preTokenize(String text) {
        return String.join(" ", tokenize(text));
    }

    private static void flushCjk(StringBuilder run, List<String> tokens) {
        int len = run.length();
        if (len == 1) {
            tokens.add(run.toString());
        } else {
            for (int i = 0; i < len - 1; i++) {
                tokens.add(run.substring(i, i + 2));
            }
        }
        run.setLength(0);
    }

    private static void flushWord(StringBuilder run, List<String> tokens) {
        if (!run.isEmpty()) {
            tokens.add(run.toString());
            run.setLength(0);
        }
    }

    private static boolean isCjk(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        // 检查当前字符属于哪个 Unicode 区块，只要落在这 4 个“汉字专属区块”之一，就认定它是汉字 。
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }
}
