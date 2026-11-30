package com.zh.tts;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PresetMapping 单测（PLAN §5.10 PresetMappingTest）：6 类情绪 → 参数映射、未知情绪回落默认、合并优先级
 */
class PresetMappingTest {

    @Test
    @DisplayName("6 类情绪映射到定稿预设值（PLAN §5.2）")
    void emotion_presets() {
        assertPreset("happy", 1.10, 1.05);
        assertPreset("veryhappy", 1.10, 1.05);
        assertPreset("angry", 1.20, 1.00);
        assertPreset("sad", 0.85, 0.95);
        assertPreset("shy", 0.95, 1.10);
        assertPreset("confused", 1.00, 1.00);
        assertPreset("daily", 1.00, 1.00);
    }

    @Test
    @DisplayName("未知情绪 / null → 回落 daily（1.0 / 1.0），不抛异常")
    void unknown_emotion_fallsBackDaily() {
        assertPreset(null, 1.00, 1.00);
        assertPreset("", 1.00, 1.00);
        assertPreset("furious", 1.00, 1.00);
    }

    @Test
    @DisplayName("归一化：大小写不敏感、去空白")
    void normalize() {
        assertEquals("angry", PresetMapping.normalizeEmotion("  ANGRY "));
        assertEquals("daily", PresetMapping.normalizeEmotion(null));
        assertEquals("daily", PresetMapping.normalizeEmotion("unknown"));
    }

    @Test
    @DisplayName("预设不含音色：voice 为 null，交给引擎默认值")
    void preset_hasNoVoice() {
        assertNull(PresetMapping.forEmotion("happy").voice());
    }

    @Test
    @DisplayName("merge：模型显式值覆盖预设，未给字段保留预设（PLAN §5.3）")
    void merge_explicitOverridesPreset() {
        TtsParam merged = PresetMapping.merge(TtsParam.of(null, 0.6, null), "happy");
        assertEquals(0.6, merged.speed(), 1e-9);   // 模型覆盖
        assertEquals(1.05, merged.pitch(), 1e-9);  // 预设保留
    }

    @Test
    @DisplayName("merge：explicit 为空时纯预设")
    void merge_emptyExplicit() {
        TtsParam merged = PresetMapping.merge(TtsParam.EMPTY, "sad");
        assertEquals(0.85, merged.speed(), 1e-9);
        assertEquals(0.95, merged.pitch(), 1e-9);
    }

    @Test
    @DisplayName("merge：explicit 为 null 同样回落到预设，不 NPE")
    void merge_nullExplicit() {
        TtsParam merged = PresetMapping.merge(null, "shy");
        assertEquals(0.95, merged.speed(), 1e-9);
        assertEquals(1.10, merged.pitch(), 1e-9);
    }

    private void assertPreset(String emotion, double speed, double pitch) {
        TtsParam p = PresetMapping.forEmotion(emotion);
        assertEquals(speed, p.speed(), 1e-9, "speed of " + emotion);
        assertEquals(pitch, p.pitch(), 1e-9, "pitch of " + emotion);
    }
}
