package com.zh.tts;

import com.zh.entity.BotMeta;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TtsParam 单测（PLAN §5.10 TtsParamTest）：voice 白名单、speed/pitch clamp 到 [0.5, 2.0]、非法值丢弃
 */
class TtsParamTest {

    @Test
    @DisplayName("合法 voice 原样保留")
    void voice_valid() {
        assertEquals("zh-CN-XiaoxiaoNeural", TtsParam.of("zh-CN-XiaoxiaoNeural", null, null).voice());
        assertEquals("voice_01", TtsParam.of(" voice_01 ", null, null).voice());
    }

    @Test
    @DisplayName("非法 voice（点号/斜杠/空格/超长）整项丢弃为 null")
    void voice_invalid() {
        assertNull(TtsParam.of("../etc/passwd", null, null).voice());
        assertNull(TtsParam.of("a/b", null, null).voice());
        assertNull(TtsParam.of("中文音色", null, null).voice());
        assertNull(TtsParam.of("x".repeat(65), null, null).voice());
    }

    @Test
    @DisplayName("speed/pitch clamp 到 [0.5, 2.0]")
    void rate_clamped() {
        assertEquals(2.0, TtsParam.of(null, 9.9, null).speed(), 1e-9);
        assertEquals(0.5, TtsParam.of(null, 0.01, null).speed(), 1e-9);
        assertEquals(1.3, TtsParam.of(null, null, 1.3).pitch(), 1e-9);
        // 边界值本身保留
        assertEquals(0.5, TtsParam.of(null, 0.5, null).speed(), 1e-9);
        assertEquals(2.0, TtsParam.of(null, 2.0, null).speed(), 1e-9);
    }

    @Test
    @DisplayName("NaN / Infinity / null 视为未指定")
    void rate_invalid() {
        assertNull(TtsParam.of(null, Double.NaN, null).speed());
        assertNull(TtsParam.of(null, Double.POSITIVE_INFINITY, null).speed());
        assertNull(TtsParam.of(null, null, null).pitch());
    }

    @Test
    @DisplayName("fromMeta：null → EMPTY；正常映射")
    void fromMeta() {
        assertTrue(TtsParam.fromMeta(null).isEmpty());

        BotMeta.TtsParam meta = new BotMeta.TtsParam();
        meta.setVoice("zh-CN-YunxiNeural");
        meta.setSpeed(1.2);
        meta.setPitch(0.9);
        TtsParam p = TtsParam.fromMeta(meta);
        assertEquals("zh-CN-YunxiNeural", p.voice());
        assertEquals(1.2, p.speed(), 1e-9);
        assertEquals(0.9, p.pitch(), 1e-9);
    }

    @Test
    @DisplayName("isEmpty：三个字段全 null 才算空")
    void isEmpty() {
        assertTrue(TtsParam.EMPTY.isEmpty());
        assertFalse(TtsParam.of("v", null, null).isEmpty());
        assertFalse(TtsParam.of(null, 1.0, null).isEmpty());
    }

    @Test
    @DisplayName("override：仅非 null 字段覆盖（模型显式值 > 预设）")
    void override_onlyNonNullFields() {
        TtsParam preset = TtsParam.of(null, 1.10, 1.05);
        TtsParam explicit = TtsParam.of("zh-CN-XiaoxiaoNeural", 0.8, null);

        TtsParam merged = preset.override(explicit);

        assertEquals("zh-CN-XiaoxiaoNeural", merged.voice()); // 模型给的就用模型的
        assertEquals(0.8, merged.speed(), 1e-9);              // 模型覆盖预设
        assertEquals(1.05, merged.pitch(), 1e-9);             // 模型没给，保留预设
    }

    @Test
    @DisplayName("override(null) 原样返回")
    void override_null() {
        TtsParam p = TtsParam.of("v", 1.0, 1.0);
        assertSame(p, p.override(null));
    }
}
