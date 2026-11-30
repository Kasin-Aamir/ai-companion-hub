package com.zh.tts;

import java.util.Map;

/**
 * 情绪到语音参数的映射表。
 *
 * <p>把「开心/生气/害羞」映射到语速与音高系数，是为了让语音的情绪
 * 与文本情绪保持一致，而不是所有回复都用同一套平淡参数。
 */
public final class PresetMapping {

    public static final String DEFAULT_EMOTION = "daily";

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

    public static TtsParam forEmotion(String emotion) {
        double[] preset = lookup(emotion);
        return TtsParam.of(null, preset[0], preset[1]);
    }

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

    public static TtsParam merge(TtsParam explicit, String emotion) {
        TtsParam preset = forEmotion(emotion);
        return explicit == null ? preset : preset.override(explicit);
    }
}
