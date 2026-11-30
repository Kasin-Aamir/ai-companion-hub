package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MemoryScore 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class MemoryScoreTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 1, 12, 0);

    @Test
    @DisplayName("综合分公式：weight + importance*5 - days*2")
    void of_formula() {
        assertEquals(65, MemoryScore.of(50, 3, 0L));
        assertEquals(51, MemoryScore.of(50, 3, 7L));
        assertEquals(15, MemoryScore.of(50, 5, 30L));
        assertEquals(115, MemoryScore.of(100, 5, 5L));
    }

    @Test
    @DisplayName("null 兜底：weight=null 按 DDL 默认 50，importance=null 按 3，days=null 按 0")
    void of_nullDefaults() {
        assertEquals(50 + 3 * 5, MemoryScore.of(null, 3, null));
        assertEquals(50 + 5 * 3 - 0, MemoryScore.of(null, null, null));
        assertEquals(50 + 15 - 4, MemoryScore.of(50, 3, 2L));

        assertEquals(0 + 5 - 0, MemoryScore.of(-10, 0, null));
        assertEquals(50 + 25 - 0, MemoryScore.of(50, 99, -5L));
    }

    @Test
    @DisplayName("用进废退核心性质：常被召回的记忆应排在同重要度的冷记忆之前")
    void of_recencyBeatsStale() {
        int fresh = MemoryScore.of(90, 3, 0L);
        int stale = MemoryScore.of(30, 3, 60L);
        assertTrue(fresh > stale, "fresh=" + fresh + " 应高于 stale=" + stale);
    }

    @Test
    @DisplayName("daysSince：lastAccessTime=null 时用 createdAt 兜底，两者皆 null 返回 0")
    void daysSince_fallbackToCreatedAt() {
        assertEquals(7, MemoryScore.daysSince(null, NOW.minusDays(7), NOW));
        assertEquals(7, MemoryScore.daysSince(NOW.minusDays(7), NOW.minusDays(30), NOW));
        assertEquals(0, MemoryScore.daysSince(null, null, NOW));

        assertEquals(0, MemoryScore.daysSince(NOW.plusDays(1), null, NOW));
    }

    @Test
    @DisplayName("强化边界：weight+step 封顶 max、不低于 0（镜像 SQL LEAST）")
    void boost_clamp() {
        assertEquals(100, MemoryScore.boosted(95, 10, 100));
        assertEquals(99, MemoryScore.boosted(95, 4, 100));
        assertEquals(10, MemoryScore.boosted(0, 10, 100));
        assertEquals(100, MemoryScore.boosted(100, 10, 100));
        assertEquals(0, MemoryScore.boosted(-5, 0, 100));
    }

    @Test
    @DisplayName("衰减边界：weight-step 兜底 0（镜像 SQL GREATEST）")
    void decay_clamp() {
        assertEquals(45, MemoryScore.decayed(50, 5));
        assertEquals(0, MemoryScore.decayed(4, 5));
        assertEquals(0, MemoryScore.decayed(0, 5));
        assertEquals(95, MemoryScore.decayed(100, 5));
    }
}
