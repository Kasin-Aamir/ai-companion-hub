package com.zh.agent.component;

import com.zh.tts.TtsParam;

/**
 * 回复结果载体（P5 前置重构，PLAN §5.3）
 * <p>
 * 改造前 {@code ResponseParser.processReply} / {@code AIService.getAIReply} 都返回 {@code String}，
 * 模型在 {@code BOT_META.tts} 里给的语音参数会在返回时丢失。本类把**文本**与**语音参数**一起带出。
 * <p>
 * <b>已否决方案</b>（PLAN §5.3）：用 {@code ConcurrentHashMap<userId, TtsParam>} 暂存——有并发竞态，不做。
 *
 * @param text 剥离元数据后的纯文本回复（直接发给主人的内容，可能为 ""）
 * @param tts  模型显式给出的语音参数，永不为 null（无则 {@link TtsParam#EMPTY}）
 */
public record ReplyResult(String text, TtsParam tts) {

    /** 纯文本结果（无语音参数），用于兜底话术与降级路径 */
    public static ReplyResult of(String text) {
        return new ReplyResult(text, TtsParam.EMPTY);
    }

    /** 空结果：text="" 且无语音参数 */
    public static final ReplyResult EMPTY = new ReplyResult("", TtsParam.EMPTY);

    /** 文本是否为空（调用方常用的兜底判断） */
    public boolean isBlank() {
        return text == null || text.isBlank();
    }

    /** 便捷取值：永不为 null 的文本 */
    public String textOrEmpty() {
        return text == null ? "" : text;
    }
}
