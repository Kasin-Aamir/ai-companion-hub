package com.zh.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.junit.jupiter.api.Assertions.*;

/**
 * TtsPreviewController 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class TtsPreviewControllerTest {

    @Test
    @DisplayName("sanitize：空/空白 → 默认台词；前后空白 trim；超长截断 200")
    void sanitize_rules() {
        assertEquals(TtsPreviewController.sanitize(null).length(), TtsPreviewController.sanitize("").length());
        assertEquals(TtsPreviewController.sanitize(null), TtsPreviewController.sanitize("   "));
        assertEquals("你好", TtsPreviewController.sanitize("  你好  "));

        String longText = "啊".repeat(300);
        assertEquals(200, TtsPreviewController.sanitize(longText).length());

        assertFalse(TtsPreviewController.sanitize(null).isBlank());
    }

    @Test
    @DisplayName("contentTypeOf：按落盘扩展名给音频 Content-Type，未知回落二进制流")
    void contentTypeOf_extensions() {
        assertEquals(MediaType.parseMediaType("audio/wav"), TtsPreviewController.contentTypeOf("/a/tts_1.wav"));
        assertEquals(MediaType.parseMediaType("audio/mpeg"), TtsPreviewController.contentTypeOf("/a/tts_2.MP3".toLowerCase()));
        assertEquals(MediaType.parseMediaType("audio/ogg"), TtsPreviewController.contentTypeOf("/a/tts_3.ogg"));
        assertEquals(MediaType.parseMediaType("audio/flac"), TtsPreviewController.contentTypeOf("/a/tts_4.flac"));
        assertEquals(MediaType.parseMediaType("audio/amr"), TtsPreviewController.contentTypeOf("/a/tts_5.amr"));
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, TtsPreviewController.contentTypeOf("/a/tts_6.silk"));
        assertEquals(MediaType.APPLICATION_OCTET_STREAM, TtsPreviewController.contentTypeOf("/a/no_ext"));
    }
}
