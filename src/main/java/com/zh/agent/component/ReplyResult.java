package com.zh.agent.component;

import com.zh.tts.TtsParam;

/**
 * 一次回复的最终产物：正文与可选语音参数。
 *
 * <p>语音参数缺省为空，调用方据此判断是否走 TTS，避免每条回复都判空。
 */
public record ReplyResult(String text, TtsParam tts) {

    public static ReplyResult of(String text) {
        return new ReplyResult(text, TtsParam.EMPTY);
    }

    public static final ReplyResult EMPTY = new ReplyResult("", TtsParam.EMPTY);

    public boolean isBlank() {
        return text == null || text.isBlank();
    }

    public String textOrEmpty() {
        return text == null ? "" : text;
    }
}
