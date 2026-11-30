package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CommentRateLimiter 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class CommentRateLimiterTest {

    private static final long MIN = 60_000L;

    @Test
    @DisplayName("窗口内达到上限即拒绝，且不新增记账")
    void limitBlocksAtThreshold() {
        CommentRateLimiter limiter = new CommentRateLimiter(3, 10 * MIN);
        assertTrue(limiter.allow("ip-a", 0));
        assertTrue(limiter.allow("ip-a", MIN));
        assertTrue(limiter.allow("ip-a", 2 * MIN));
        assertFalse(limiter.allow("ip-a", 3 * MIN));
        assertEquals(3, limiter.used("ip-a", 3 * MIN));

        assertTrue(limiter.allow("ip-b", 3 * MIN));
    }

    @Test
    @DisplayName("窗口滑出后配额恢复")
    void quotaRecoversAfterWindow() {
        CommentRateLimiter limiter = new CommentRateLimiter(2, 10 * MIN);
        assertTrue(limiter.allow("ip-a", 0));
        assertTrue(limiter.allow("ip-a", MIN));
        assertFalse(limiter.allow("ip-a", 2 * MIN));

        assertTrue(limiter.allow("ip-a", 11 * MIN));
        assertEquals(1, limiter.used("ip-a", 11 * MIN));
    }

    @Test
    @DisplayName("空/blank key 兜 unknown 桶，不影响限频语义")
    void blankKeyFallsBack() {
        CommentRateLimiter limiter = new CommentRateLimiter(1, 10 * MIN);
        assertTrue(limiter.allow(null, 0));
        assertFalse(limiter.allow("", MIN));
        assertFalse(limiter.allow("   ", 2 * MIN));
        assertTrue(limiter.allow("ip-c", 2 * MIN));
    }

    @Test
    @DisplayName("key 数超清扫阈值时过期桶被回收，配额语义不变")
    void sweepReclaimsStaleBuckets() {
        CommentRateLimiter limiter = new CommentRateLimiter(1, MIN);
        for (int i = 0; i < CommentRateLimiter.SWEEP_THRESHOLD + 10; i++) {
            limiter.allow("ip-" + i, 0);
        }

        for (int i = 0; i < 20; i++) {
            assertTrue(limiter.allow("late-" + i, 5 * MIN));
        }

        assertTrue(limiter.allow("ip-0", 5 * MIN));
    }

    @Test
    @DisplayName("limit/window 非法入参被 clamp 到 ≥1，不死循环不异常")
    void ctorClamps() {
        CommentRateLimiter limiter = new CommentRateLimiter(0, 0);
        assertTrue(limiter.allow("a", 0));
        assertFalse(limiter.allow("a", 0));
        assertTrue(limiter.allow("a", 1));
    }
}
