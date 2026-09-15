package com.smartrecruit.job.util;

import java.util.List;
import java.util.regex.Matcher;

/**
 * 从原文里截出"可复核的取证片段"的小工具。
 *
 * <p><b>为什么需要它：</b>T19 的铁律是"每条判断都必须带 {@code matchedText} 原文引用"。
 * 直接把整个 description 塞进 matchedText 是最省事的，但那样用户看到的是一整段几百字的
 * 文本，根本看不出到底命中了哪个词 —— 等于没有证据。所以一律截成
 * 「命中词前后若干字」的短片段，人眼一眼就能在原文里找到并核对。
 *
 * <p>全部方法对 null 输入返回 null，调用方无需判空。
 */
public final class TextEvidence {

    /** 摘录默认半径：命中词前后各 8 个字。够定位，又不至于把整段拖出来。 */
    public static final int DEFAULT_RADIUS = 8;

    private TextEvidence() {
    }

    /**
     * 在 text 里找 keyword 第一次出现的位置，截出前后各 radius 个字的片段。
     *
     * @return 命中返回片段（如 {@code …规模：20-99人；招聘者：…}）；未命中或输入为空返回 null
     */
    public static String excerpt(String text, String keyword, int radius) {
        if (text == null || keyword == null || keyword.isEmpty()) {
            return null;
        }
        int idx = text.indexOf(keyword);
        if (idx < 0) {
            return null;
        }
        return excerptAt(text, idx, idx + keyword.length(), radius);
    }

    /**
     * 按已 find() 成功的 {@link Matcher} 位置截片段（正则命中场景用它，避免二次查找）。
     *
     * <p>必须把原文 text 一起传进来：{@link Matcher} 不向外部暴露输入串的引用，
     * 只靠 matcher 本身拿不到原文 —— 这是本方法签名带两个参数的原因。
     */
    public static String excerptAt(String text, Matcher matcher, int radius) {
        if (text == null || matcher == null) {
            return null;
        }
        return excerptAt(text, matcher.start(), matcher.end(), radius);
    }

    /**
     * 按给定区间截片段。
     *
     * @param start 命中起始下标（含）
     * @param end   命中结束下标（不含）
     */
    public static String excerptAt(String text, int start, int end, int radius) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        int from = Math.max(0, start - radius);
        int to = Math.min(text.length(), end + radius);
        StringBuilder sb = new StringBuilder();
        if (from > 0) {
            sb.append('…');
        }
        sb.append(text, from, to);
        if (to < text.length()) {
            sb.append('…');
        }
        return sb.toString();
    }

    /**
     * 返回 keywords 里第一个在 text 中命中的关键词。
     *
     * @return 命中的关键词；全未命中或输入为空返回 null
     */
    public static String findFirstKeyword(String text, List<String> keywords) {
        if (text == null || keywords == null) {
            return null;
        }
        for (String keyword : keywords) {
            if (keyword != null && !keyword.isEmpty() && text.contains(keyword)) {
                return keyword;
            }
        }
        return null;
    }

    /** 取文本前 n 个字（超出部分用 … 表示），用于"描述过短"这类需要展示原文的信号。 */
    public static String head(String text, int n) {
        if (text == null) {
            return null;
        }
        if (text.length() <= n) {
            return text;
        }
        return text.substring(0, n) + '…';
    }

    /** 去掉全部空白字符后的长度，用于"描述过短"判定（换行、全角空格都不应算作有效内容）。 */
    public static int lengthWithoutWhitespace(String text) {
        if (text == null) {
            return 0;
        }
        return text.replaceAll("\\s+", "").length();
    }
}
