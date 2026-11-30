package com.zh.tts;

import java.util.Map;

/**
 * 情绪 → 语音参数预设映射（P5，PLAN §5.2，纯函数）
 * <p>
 * 这是 {@link PresetMappingTtsEngine} 的全部"智能"所在，抽成纯函数以便单测直接覆盖
 * （PLAN §5.10 PresetMappingTest）。
 * <p>
 * 定稿表（PLAN §5.2）：
 * <pre>
 * happy / veryhappy  1.10 / 1.05
 * angry              1.20 / 1.00
 * sad                0.85 / 0.95
 * shy                0.95 / 1.10
 * confused           1.00 / 1.00
 * daily              1.00 / 1.00
 * </pre>
 * 未知情绪 / null → 回落 {@code daily}（1.0 / 1.0），避免"时好时坏"（PLAN §10-12 定稿）。
 * <p>
 * 音色不在这里映射：预设只管 speed/pitch，voice 仍取模型显式值或引擎默认。
 */
public final class PresetMapping {

    /** 缺省情绪：无标签且无 mood_today 时回落它（PLAN §10-12） */
    public static final String DEFAULT_EMOTION = "daily";

    /** 情绪 → {speed, pitch}；speed 在 [0], pitch 在 [1] */
    private static final Map<String, double[]> PRESETS = Map.of(
            "happy", new double[]{1.10, 1.05},
            "veryhappy", new double[]{1.10, 1.05},
            "angry", new double[]{1.20, 1.00},
            "sad", new double[]{0.85, 0.95},
            "shy", new double[]{0.95, 1.10},
            "confused", new double[]{1.00, 1.00},
            "daily", new double[]{1.00, 1.00}
    );

    private PresetMapping() {
    }

    /**
     * 把情绪标签翻译成参数预设。
     *
     * @param emotion 情绪标签，可为 null / 未知值
     * @return 永不为 null；未知情绪回落 daily 的 （1.0, 1.0）
     */
    public static TtsParam forEmotion(String emotion) {
        double[] preset = lookup(emotion);
        return TtsParam.of(null, preset[0], preset[1]);
    }

    /** 情绪归一化：未知 / 空白统一成 daily */
    public static String normalizeEmotion(String emotion) {
        if (emotion == null) {
            return DEFAULT_EMOTION;
        }
        String e = emotion.trim().toLowerCase();
        return PRESETS.containsKey(e) ? e : DEFAULT_EMOTION;
    }

    private static double[] lookup(String emotion) {
        return PRESETS.getOrDefault(normalizeEmotion(emotion), PRESETS.get(DEFAULT_EMOTION));
    }

    /**
     * 合并优先级（PLAN §5.3）：模型显式值 > 情绪预设 > 引擎默认。
     *
     * @param explicit 模型 {@code BOT_META.tts} 给出的参数，可为 null / EMPTY
     * @param emotion  情绪标签，可为 null
     * @return 合并结果：预设作底，模型非 null 字段覆盖；永不为 null
     */
    public static TtsParam merge(TtsParam explicit, String emotion) {
        TtsParam preset = forEmotion(emotion);
        return explicit == null ? preset : preset.override(explicit);
    }
}
