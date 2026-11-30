package com.zh.qzone;

import com.zh.handler.ReplyTagParser;

/**
 * 说说/朋友圈文本纯函数工具（PLAN §12，铁律⑤配 {@code QzoneTextsTest}）。
 * <p>
 * 把「AI 是否愿意发」和「AI 给的正文」的判定收敛到一处，
 * 定时任务、主人指令、[zone] 标签三条触发路径共用，避免行为漂移。
 */
public final class QzoneTexts {

    /** AI 明确表示"不想发"的信号词（出现在回复任何位置都算拒绝） */
    private static final String[] REFUSALS = {"不想发", "不发", "没必要发", "懒得发"};

    private static final ReplyTagParser TAG_PARSER = new ReplyTagParser();

    private static final int MAX_LENGTH = 200;

    private QzoneTexts() {
    }

    /**
     * AI 输出 → 说说/朋友圈正文。
     * <ol>
     *   <li>空 / NO / 拒绝信号词 → null（她今天不想发）；</li>
     *   <li>剥掉 [...] 标签、竖线替换为逗号（复用 ReplyTagParser.cleanText，与聊天链路同一套清洗）；</li>
     *   <li>超长截断到 {@value #MAX_LENGTH} 字，防止刷屏式长文。</li>
     * </ol>
     */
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
        // 与聊天发送同一套清洗：去 [标签]，| 换成逗号（竖线是分段符不该出现在说说正文里）
        text = TAG_PARSER.parse(text).cleanText().replace("|", "，").trim();
        if (text.isEmpty()) {
            return null;
        }
        return text.length() > MAX_LENGTH ? text.substring(0, MAX_LENGTH) : text;
    }
}
