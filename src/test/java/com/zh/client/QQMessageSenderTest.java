package com.zh.client;

import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QQMessageSender 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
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
