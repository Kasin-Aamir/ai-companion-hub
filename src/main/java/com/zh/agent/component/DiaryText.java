package com.zh.agent.component;

import com.zh.handler.ReplyTagParser;

/**
 * 日记文本清洗（2026-11-16）。
 * <p>
 * 03:00 写日记走的是模型生成；历史数据里出现过带 [voice]/[daily] 标签、`|` 分段、
 * “日记——”前缀的“聊天式日记”。这些原文一旦被注入 prompt 或“手滑发日记”功能拼进回复，
 * 就会把标签和分段符号直接暴露给主人。本类统一清洗成纯文本。
 */
public final class DiaryText {

    private static final ReplyTagParser PARSER = new ReplyTagParser();

    private DiaryText() {
    }

    /** 去标签 / 竖线转逗号 / 去“日记——”前缀 / 截断，返回可直接展示或注入的纯文本 */
    public static String clean(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = PARSER.parse(raw).cleanText();
        // 分段竖线 → 逗号（避免日记原文再次被拆成多个气泡），并去掉标题式前缀
        text = text.replaceAll("\\s*[|｜]\\s*", "，");
        text = text.replaceAll("(?m)^\\s*日记\\s*(?:[—\\-]{1,}|[:：])\\s*", "");
        text = text.replaceAll("—{2,}", "");
        text = text.replaceAll("\\s+", " ").trim();
        if (text.length() > 300) {
            text = text.substring(0, 300) + "…";
        }
        return text;
    }
}
