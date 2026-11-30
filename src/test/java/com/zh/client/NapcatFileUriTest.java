package com.zh.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

import static org.junit.jupiter.api.Assertions.*;

/**
 * file:// URI 构建单测（铁律⑤，2026-11-06 实锤后补）：
 * File.toURI() 的单斜杠形态（file:/D:/...）NapCat 解析不了会静默丢弃，
 * 必须产出三斜杠 + canonical（无 /./ 段）的 file:///D:/... 形态。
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
