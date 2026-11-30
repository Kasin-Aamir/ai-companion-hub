package com.zh.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NapCatClientProbe 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class NapCatClientProbeTest {

    @Test
    @DisplayName("retcode=0 且 data.online=true → 在线")
    void online_ok() {
        assertTrue(NapCatClient.probeSaysOnline(
                "{\"status\":\"ok\",\"retcode\":0,\"data\":{\"online\":true,\"good\":true}}"));
    }

    @Test
    @DisplayName("data.online=false → 离线（假在线）")
    void online_false() {
        assertFalse(NapCatClient.probeSaysOnline(
                "{\"status\":\"ok\",\"retcode\":0,\"data\":{\"online\":false}}"));
    }

    @Test
    @DisplayName("retcode 非 0（登录失效/风控，如 1205）→ 离线")
    void retcode_failed() {
        assertFalse(NapCatClient.probeSaysOnline(
                "{\"status\":\"failed\",\"retcode\":1205,\"message\":\"账号已掉线\"}"));
    }

    @Test
    @DisplayName("字段缺失/非法 JSON → 保守视为在线（不误伤）")
    void unknown_treated_online() {
        assertTrue(NapCatClient.probeSaysOnline("{\"retcode\":0,\"data\":{\"foo\":1}}"));
        assertTrue(NapCatClient.probeSaysOnline("not-json"));
    }

    @Test
    @DisplayName("离线闸门：状态翻转只上报一次；离线期间 isReady=false")
    void gate_transition() {
        QQMessageSender sender = new QQMessageSender();
        assertTrue(sender.isAccountOnline(), "初始默认在线");

        assertTrue(sender.setAccountOnline(false), "首次置离线应报告翻转");
        assertFalse(sender.setAccountOnline(false), "重复置离线不再报告翻转");
        assertFalse(sender.isAccountOnline());
        assertFalse(sender.isReady());

        assertTrue(sender.setAccountOnline(true), "恢复在线应报告翻转");
        assertFalse(sender.setAccountOnline(true), "重复置在线不再报告翻转");
        assertTrue(sender.isAccountOnline());

    }

    @Test
    @DisplayName("离线期间发送一律失败（调用方走各自降级），不抛异常")
    void offline_send_rejected() {
        QQMessageSender sender = new QQMessageSender();
        sender.setAccountOnline(false);
        assertDoesNotThrow(() -> {
            assertFalse(sender.sendPrivate(123L, "hi"));
            assertFalse(sender.sendGroup(456L, "hi"));
            assertFalse(sender.sendPrivateRecord(123L, "QUJD"));
        });
    }
}
