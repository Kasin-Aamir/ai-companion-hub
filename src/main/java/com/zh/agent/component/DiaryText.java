package com.zh.agent.component;

import com.zh.handler.ReplyTagParser;

/**
 * 日记正文清洗器。
 *
 * <p>模型写日记时容易残留表情标签、竖线分隔符和「日记：」这类自述前缀，
 * 直接落库会让日记页出现脏文本，因此在写库前统一收敛为可读正文。
 */
public final class DiaryText {

    private static final ReplyTagParser PARSER = new ReplyTagParser();

    private DiaryText() {
    }

    public static String clean(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = PARSER.parse(raw).cleanText();
        // 竖线是模型常用的换行替代，转成逗号更接近日记口吻
        text = text.replaceAll("\\s*[|｜]\\s*", "，");
        text = text.replaceAll("(?m)^\\s*日记\\s*(?:[—\\-]{1,}|[:：])\\s*", "");
        text = text.replaceAll("—{2,}", "");
        text = text.replaceAll("\\s+", " ").trim();
        // 日记页按单屏展示，超长会撑破卡片，故截断
        if (text.length() > 300) {
            text = text.substring(0, 300) + "…";
        }
        return text;
    }
}
