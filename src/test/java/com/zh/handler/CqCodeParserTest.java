package com.zh.handler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * CqCodeParser 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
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
        String raw = "[CQ:reply,id=123][CQ:at,qq=100000000] 在吗";
        assertEquals("@100000000 在吗", CqCodeParser.toPlainText(raw));
    }

    @Test
    void ordinaryTextAndUnicodeEmojiSurvive() {
        assertEquals("哈哈😭 真的假的", CqCodeParser.toPlainText("哈哈😭 真的假的"));
    }
}
