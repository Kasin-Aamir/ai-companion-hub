package com.zh.tts;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TtsLocalPresets 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class TtsLocalPresetsTest {

    @Test
    @DisplayName("解析：合法 JSON → 全字段就位；emotions 支持中英文逗号/分号/空白分隔并统一小写")
    void parse_valid() {
        String json = "[{\"name\":\"撒娇\",\"voice\":\"E:\\\\a\\\\ref_8s.wav\",\"prompt\":\"宝宝\",\"emotions\":\"Happy， VERYHAPPY;shy sad\"}]";
        List<TtsLocalPresets.RefPreset> presets = TtsLocalPresets.parse(json);
        assertEquals(1, presets.size());
        TtsLocalPresets.RefPreset p = presets.get(0);
        assertEquals("撒娇", p.name());
        assertEquals("E:\\a\\ref_8s.wav", p.voice());
        assertEquals("宝宝", p.prompt());
        assertEquals(List.of("happy", "veryhappy", "shy", "sad"), p.emotions());
    }

    @Test
    @DisplayName("解析：name/prompt/emotions 缺省 → 空串/空列表，不炸")
    void parse_missingOptionalFields() {
        List<TtsLocalPresets.RefPreset> presets = TtsLocalPresets.parse("[{\"voice\":\"/a/b.wav\"}]");
        assertEquals(1, presets.size());
        assertEquals("", presets.get(0).name());
        assertEquals("", presets.get(0).prompt());
        assertTrue(presets.get(0).emotions().isEmpty());
    }

    @Test
    @DisplayName("解析防御：空/空白/坏 JSON/非数组/缺 voice/数字字段/整体类型错 → 空列表或跳过坏项")
    void parse_defensive() {
        assertTrue(TtsLocalPresets.parse(null).isEmpty());
        assertTrue(TtsLocalPresets.parse("").isEmpty());
        assertTrue(TtsLocalPresets.parse("   ").isEmpty());
        assertTrue(TtsLocalPresets.parse("不是 JSON").isEmpty());
        assertTrue(TtsLocalPresets.parse("{\"voice\":\"/a.wav\"}").isEmpty());
        assertTrue(TtsLocalPresets.parse("[42]").isEmpty());
        assertTrue(TtsLocalPresets.parse("[{\"name\":\"没路径\"}]").isEmpty());

        List<TtsLocalPresets.RefPreset> mixed = TtsLocalPresets.parse(
                "[{\"name\":\"坏\"},{\"voice\":\"/a.wav\",\"name\":\"好\"}]");
        assertEquals(1, mixed.size());
        assertEquals("好", mixed.get(0).name());
    }

    @Test
    @DisplayName("pick：命中第一条含该情绪的预设；大小写不敏感；未命中/无情绪/空池 → null")
    void pick_matching() {
        List<TtsLocalPresets.RefPreset> presets = TtsLocalPresets.parse("["
                + "{\"name\":\"撒娇\",\"voice\":\"/a.wav\",\"prompt\":\"p1\",\"emotions\":\"happy,veryhappy\"},"
                + "{\"name\":\"委屈\",\"voice\":\"/b.wav\",\"prompt\":\"p2\",\"emotions\":\"sad\"}"
                + "]");
        assertEquals("撒娇", TtsLocalPresets.pick(presets, "happy").name());
        assertEquals("撒娇", TtsLocalPresets.pick(presets, "VERYHAPPY").name());
        assertEquals("委屈", TtsLocalPresets.pick(presets, " sad ").name());
        assertNull(TtsLocalPresets.pick(presets, "angry"));
        assertNull(TtsLocalPresets.pick(presets, null));
        assertNull(TtsLocalPresets.pick(presets, "  "));
        assertNull(TtsLocalPresets.pick(null, "happy"));
        assertNull(TtsLocalPresets.pick(List.of(), "happy"));
    }

    @Test
    @DisplayName("不带 emotions 的预设不参与匹配（它只是后台快捷切换的候选）")
    void pick_presetWithoutEmotions_neverMatches() {
        List<TtsLocalPresets.RefPreset> presets = TtsLocalPresets.parse(
                "[{\"name\":\"新撒娇\",\"voice\":\"/sooth.wav\",\"prompt\":\"p\"}]");
        assertNull(TtsLocalPresets.pick(presets, "happy"));
        assertNull(TtsLocalPresets.pick(presets, "sad"));
    }
}
