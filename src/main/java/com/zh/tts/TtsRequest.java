package com.zh.tts;

/**
 * 一次语音合成请求（P5，PLAN §5.2）
 * <p>
 * 三个引擎共用同一份入参，避免各自定义参数结构。
 * 字段含义：
 * <ul>
 *   <li>{@code text} —— 待合成文本（已清洗，不含 [标签] 与分段竖线）</li>
 *   <li>{@code emotion} —— 情绪标签（happy/angry/sad/shy/confused/daily/veryhappy），驱动
 *       {@code PresetMappingTtsEngine} 的参数预设；可空</li>
 *   <li>{@code voice} / {@code speed} / {@code pitch} —— 已合并后的最终参数；null 表示回落引擎默认</li>
 * </ul>
 *
 * @param text    待合成文本，不可为 null
 * @param emotion 情绪标签，可为 null
 * @param voice   音色 id，可为 null
 * @param speed   语速倍率 [0.5, 2.0]，可为 null
 * @param pitch   音调倍率 [0.5, 2.0]，可为 null
 */
public record TtsRequest(String text, String emotion, String voice, Double speed, Double pitch) {

    /** 便捷构造：从文本 + 已合并的 {@link TtsParam} 派生，emotion 另行给出 */
    public static TtsRequest of(String text, String emotion, TtsParam param) {
        TtsParam p = param == null ? TtsParam.EMPTY : param;
        return new TtsRequest(text, emotion, p.voice(), p.speed(), p.pitch());
    }

    /** 把合并后的参数投影回 TtsParam（供日志/测试使用） */
    public TtsParam toParam() {
        return TtsParam.of(voice, speed, pitch);
    }

    /** 语速：未指定时回落 1.0 */
    public double speedOrDefault() {
        return speed == null ? 1.0 : speed;
    }

    /** 音调：未指定时回落 1.0 */
    public double pitchOrDefault() {
        return pitch == null ? 1.0 : pitch;
    }
}
