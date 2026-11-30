package com.zh.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NapcatFileUri 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class NapcatFileUriTest {

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("Windows 绝对路径 → file:/// 三斜杠且无 /./ 段")
    void windowsPathToTripleSlashUri() {
        String uri = QQMessageSender.toNapcatFileUri("<LOCAL_DIR>\\Word\\QQbot\\.\\data\\audio\\voice.wav");
        assertNotNull(uri);
        assertTrue(uri.startsWith("file:///D:/"), "必须三斜杠起步: " + uri);
        assertFalse(uri.contains("/./"), "不允许残留 /./ 段: " + uri);
        assertTrue(uri.endsWith("data/audio/voice.wav"), "正斜杠分隔: " + uri);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    @DisplayName("相对路径也能 canonical 成绝对 file:/// URI")
    void relativePathResolvesToAbsolute() {
        String uri = QQMessageSender.toNapcatFileUri("./data/audio/voice.wav");
        assertNotNull(uri);
        assertTrue(uri.startsWith("file:///"), uri);
        assertFalse(uri.contains("/./"), uri);
    }

    @Test
    @DisplayName("null/空路径返回 null（调用方回退 base64）")
    void nullPathReturnsNull() {
        assertNull(QQMessageSender.toNapcatFileUri(null));
        assertNull(QQMessageSender.toNapcatFileUri(""));
    }
}
