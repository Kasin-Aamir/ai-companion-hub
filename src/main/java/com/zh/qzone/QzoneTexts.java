package com.zh.qzone;

import com.zh.handler.ReplyTagParser;

/**
 * 说说正文的清洗与拒绝话术识别。
 *
 * <p>先判断模型是否在推脱，再清洗正文并限长，是为了避免把「不想发」这类
 * 元话语当成说说内容直接发出去。
 */
public final class QzoneTexts {

    private static final String[] REFUSALS = {"不想发", "不发", "没必要发", "懒得发"};

    private static final ReplyTagParser TAG_PARSER = new ReplyTagParser();

    private static final int MAX_LENGTH = 200;

    private QzoneTexts() {
    }

    public static String normalize(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim();
        if (text.toUpperCase().startsWith("NO")) {
            return null;
        }
        for (String refusal : REFUSALS) {
            if (text.contains(refusal)) {
                return null;
            }
        }

        text = TAG_PARSER.parse(text).cleanText().replace("|", "，").trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) : text;
    }
}
