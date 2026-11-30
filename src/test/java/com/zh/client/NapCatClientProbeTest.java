package com.zh.client;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 探活在线判定纯函数 + 发送出口账号离线闸门单测。
 * <p>
 * 背景（2026-11-10 风控假在线修复）：账号被风控踢下线时 NapCat 的 WS 依然连着，
 * 旧逻辑只看 isOpen() 导致消息照发、全部静默丢失。现在探活 get_status 的
 * retcode / data.online 判定账号在线状态，离线期间发送出口统一拒发。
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
        // isReady 此处仍为 false（未注册 WS 连接，current==null），连接维度的检查不归本用例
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
