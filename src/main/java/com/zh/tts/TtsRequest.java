package com.zh.tts;

/**
 * 语音合成请求体。
 *
 * <p>字段与本地引擎的接口约定一一对应，单独建模是为了避免用 Map 拼接时
 * 漏字段或类型不一致而到运行时才暴露。
 */
public record TtsRequest(String text, String emotion, String voice, Double speed, Double pitch) {

    public static TtsRequest of(String text, String emotion, TtsParam param) {
        TtsParam p = param == null ? TtsParam.EMPTY : param;
        return new TtsRequest(text, emotion, p.voice(), p.speed(), p.pitch());
    }

    public TtsParam toParam() {
        return TtsParam.of(voice, speed, pitch);
    }

    public double speedOrDefault() {
        return speed == null ? 1.0 : speed;
    }

    public double pitchOrDefault() {
        return pitch == null ? 1.0 : pitch;
    }
}
