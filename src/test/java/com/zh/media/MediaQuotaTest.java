package com.zh.media;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MediaQuota 纯逻辑单测（P2 额度体系；铁律④：纯逻辑类必配单测）。
 */
class MediaQuotaTest {

    private static final long NOW = 1_700_000_000_000L;
    private static final long MIN = 60_000L;

    // ===== shareAllowed：日配额 =====

    @Test
    void 分享配额为0等于禁用() {
        var d = MediaQuota.shareAllowed(NOW, 0, 30, 0, 0);
        assertFalse(d.allow());
    }

    @Test
    void 日配额用尽后拒绝() {
        var d = MediaQuota.shareAllowed(NOW, 0, 30, 5, 5);
        assertFalse(d.allow());
        assertTrue(d.reason().contains("配额"));
    }

    @Test
    void 配额内且从未分享过_放行() {
        var d = MediaQuota.shareAllowed(NOW, 0, 30, 0, 5);
        assertTrue(d.allow());
    }

    @Test
    void 配额内且间隔已过_放行() {
        var d = MediaQuota.shareAllowed(NOW, NOW - 31 * MIN, 30, 1, 5);
        assertTrue(d.allow());
    }

    @Test
    void 间隔未到_拒绝() {
        var d = MediaQuota.shareAllowed(NOW, NOW - 29 * MIN, 30, 1, 5);
        assertFalse(d.allow());
        assertTrue(d.reason().contains("分钟"));
    }

    @Test
    void 间隔配置为0_不设间隔限制() {
        var d = MediaQuota.shareAllowed(NOW, NOW - 1000, 0, 1, 5);
        assertTrue(d.allow());
    }

    @Test
    void 恰好到达间隔边界_放行() {
        var d = MediaQuota.shareAllowed(NOW, NOW - 30 * MIN, 30, 1, 5);
        assertTrue(d.allow());
    }

    // ===== isSameDay：跨天清零依据 =====

    @Test
    void 同一天() {
        assertTrue(MediaQuota.isSameDay("2026-11-04", "2026-11-04"));
    }

    @Test
    void 跨天() {
        assertFalse(MediaQuota.isSameDay("2026-11-04", "2026-11-05"));
    }

    @Test
    void 首次记录日期键为null_视为跨天需清零() {
        assertFalse(MediaQuota.isSameDay(null, "2026-11-04"));
    }

    @Test
    void 评论_配额为零即禁用() {
        var d = MediaQuota.commentAllowed(1_000_000L, 0, 0, 0);
        assertFalse(d.allow());
    }

    @Test
    void 评论_日配额用尽() {
        var d = MediaQuota.commentAllowed(1_000_000L, 0, 3, 3);
        assertFalse(d.allow());
    }

    @Test
    void 评论_距上次不足十分钟拦截_超过放行() {
        long now = 60 * 60_000L;
        assertFalse(MediaQuota.commentAllowed(now, now - 5 * 60_000L, 1, 5).allow());
        assertTrue(MediaQuota.commentAllowed(now, now - 11 * 60_000L, 1, 5).allow());
    }

    @Test
    void 评论_首次无间隔闸() {
        assertTrue(MediaQuota.commentAllowed(1_000_000L, 0, 0, 5).allow());
    }
}
