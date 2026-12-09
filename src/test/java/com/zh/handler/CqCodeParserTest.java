package com.zh.handler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * CqCodeParser 纯函数单测（2026-11-16）：
 * QQ 表情不再以 [CQ:face,...] 原文喂给模型，而是转成好读的中文标签。
 */
class CqCodeParserTest {

    @Test
    void faceBecomesReadableLabel() {
        String raw = "[CQ:face,id=11,raw={\"faceIndex\":11,\"faceText\":null,\"faceType\":1}]";
        assertEquals("[表情:发怒]", CqCodeParser.toPlainText(raw));
    }

    @Test
    void unknownFaceFallsBackToId() {
        String raw = "[CQ:face,id=999]";
        assertEquals("[表情:999]", CqCodeParser.toPlainText(raw));
    }

    @Test
    void mixedTextKeepsUserWords() {
        String raw = "你干嘛[CQ:face,id=13]啊";
        assertEquals("你干嘛[表情:呲牙]啊", CqCodeParser.toPlainText(raw));
    }

    @Test
    void imageAndVoiceBecomePlaceholders() {
        assertEquals("[图片]", CqCodeParser.toPlainText("[CQ:image,file=a.jpg,url=https://x/a.jpg]"));
        assertEquals("[语音]", CqCodeParser.toPlainText("[CQ:record,file=a.silk]"));
    }

    @Test
    void quotePayloadIsDropped() {
        String raw = "[CQ:reply,id=123][CQ:at,qq=123456789] 在吗";
        assertEquals("@123456789 在吗", CqCodeParser.toPlainText(raw));
    }

    @Test
    void ordinaryTextAndUnicodeEmojiSurvive() {
        assertEquals("哈哈😭 真的假的", CqCodeParser.toPlainText("哈哈😭 真的假的"));
    }

    @Test
    void newFaceUsesFaceTextFromRawJson() {
        // 新表情（菜汪 / 大怨种这类）id 不在旧表里，中文名藏在 raw.faceText
        String raw = "[CQ:face,id=314,raw={\"faceIndex\":314,\"faceText\":\"菜汪\",\"faceType\":1}]";
        assertEquals("[表情:菜汪]", CqCodeParser.toPlainText(raw));
    }

    @Test
    void nullFaceTextFallsBackToLegacyTable() {
        String raw = "[CQ:face,id=11,raw={\"faceIndex\":11,\"faceText\":null,\"faceType\":1}]";
        assertEquals("[表情:发怒]", CqCodeParser.toPlainText(raw));
    }

    @Test
    void mfaceUsesTextLabel() {
        assertEquals("[表情包:大怨种]", CqCodeParser.toPlainText("[CQ:mface,id=8,text=大怨种]"));
        assertEquals("[表情包]", CqCodeParser.toPlainText("[CQ:mface,id=8]"));
    }
}
