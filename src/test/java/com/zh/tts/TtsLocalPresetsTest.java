package com.zh.tts;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TtsLocalPresets 单测（铁律⑤：纯逻辑必配单测）。
 * <p>
 * 覆盖：防御式解析（空/坏 JSON/非数组/缺 voice/字段类型错）、emotions 多分隔符、
 * 大小写不敏感命中、首条命中优先、没命中/没给情绪回落 null。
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
        assertTrue(TtsLocalPresets.parse("{\"voice\":\"/a.wav\"}").isEmpty()); // 对象不是数组
        assertTrue(TtsLocalPresets.parse("[42]").isEmpty());                   // 数组元素不是对象
        assertTrue(TtsLocalPresets.parse("[{\"name\":\"没路径\"}]").isEmpty()); // 缺 voice 的项被丢弃
        // 坏项跳过、好项保留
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
        assertNull(TtsLocalPresets.pick(presets, "angry")); // 未命中
        assertNull(TtsLocalPresets.pick(presets, null));    // 没给情绪
        assertNull(TtsLocalPresets.pick(presets, "  "));    // 空白情绪
        assertNull(TtsLocalPresets.pick(null, "happy"));    // 空池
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
