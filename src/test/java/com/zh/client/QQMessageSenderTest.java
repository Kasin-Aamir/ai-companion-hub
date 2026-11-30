package com.zh.client;

import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QQMessageSender 语音段单测：锁死「record 必须用消息段数组」这个 NapCat 兼容性约束。
 * <p>
 * 背景（真机实测）：CQ 字符串形态 {@code [CQ:record,file=base64://...]} 会被 NapCat
 * 回 retcode 1200「文件消息缺少参数」；数组形态 {@code [{"type":"record",...}]} 才能发出。
 */
class QQMessageSenderTest {

    @Test
    @DisplayName("语音消息段结构：[{type:record, data:{file:base64://...}}]")
    void recordMessage_shape() {
        ArrayNode arr = QQMessageSender.recordMessage("QUJD");
        assertEquals(1, arr.size());
        assertEquals("record", arr.get(0).get("type").asText());
        assertEquals("base64://QUJD", arr.get(0).get("data").get("file").asText());
    }

    @Test
    @DisplayName("连接不可用 → 返回 false（调用方据此降级纯文本），不抛异常")
    void notReady_returnsFalse() {
        QQMessageSender sender = new QQMessageSender();
        assertFalse(sender.isReady());
        assertDoesNotThrow(() -> {
            assertFalse(sender.sendPrivateRecord(123L, "QUJD"));
            assertFalse(sender.sendGroupRecord(456L, "QUJD"));
        });
    }
}
