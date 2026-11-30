package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MemoryScore 纯函数单测（P2，PLAN §2.8）：不依赖 Spring/Redis/MySQL。
 * 锁定综合分公式 + null 访问时间兜底 + 强化/衰减边界——这三组语义在 DB 侧
 * 分别镜像为 ORDER BY 表达式、COALESCE、LEAST/GREATEST，环境回归时人工对拍。
 */
class MemoryScoreTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 1, 12, 0);

    @Test
    @DisplayName("综合分公式：weight + importance*5 - days*2")
    void of_formula() {
        assertEquals(65, MemoryScore.of(50, 3, 0L));   // 50 + 15 - 0
        assertEquals(51, MemoryScore.of(50, 3, 7L));   // 50 + 15 - 14
        assertEquals(15, MemoryScore.of(50, 5, 30L));  // 50 + 25 - 60
        assertEquals(115, MemoryScore.of(100, 5, 5L)); // 100 + 25 - 10
    }

    @Test
    @DisplayName("null 兜底：weight=null 按 DDL 默认 50，importance=null 按 3，days=null 按 0")
    void of_nullDefaults() {
        assertEquals(50 + 3 * 5, MemoryScore.of(null, 3, null));
        assertEquals(50 + 5 * 3 - 0, MemoryScore.of(null, null, null));
        assertEquals(50 + 15 - 4, MemoryScore.of(50, 3, 2L));
        // 离谱值防御：负权重夹 0、importance 夹 1..5、负天数夹 0
        assertEquals(0 + 5 - 0, MemoryScore.of(-10, 0, null));
        assertEquals(50 + 25 - 0, MemoryScore.of(50, 99, -5L));
    }

    @Test
    @DisplayName("用进废退核心性质：常被召回的记忆应排在同重要度的冷记忆之前")
    void of_recencyBeatsStale() {
        int fresh = MemoryScore.of(90, 3, 0L);   // 刚被召回强化过
        int stale = MemoryScore.of(30, 3, 60L);  // 两个月没人提
        assertTrue(fresh > stale, "fresh=" + fresh + " 应高于 stale=" + stale);
    }

    @Test
    @DisplayName("daysSince：lastAccessTime=null 时用 createdAt 兜底，两者皆 null 返回 0")
    void daysSince_fallbackToCreatedAt() {
        assertEquals(7, MemoryScore.daysSince(null, NOW.minusDays(7), NOW));
        assertEquals(7, MemoryScore.daysSince(NOW.minusDays(7), NOW.minusDays(30), NOW));
        assertEquals(0, MemoryScore.daysSince(null, null, NOW));
        // 未来时间防御：不产生负数
        assertEquals(0, MemoryScore.daysSince(NOW.plusDays(1), null, NOW));
    }

    @Test
    @DisplayName("强化边界：weight+step 封顶 max、不低于 0（镜像 SQL LEAST）")
    void boost_clamp() {
        assertEquals(100, MemoryScore.boosted(95, 10, 100));  // 105 -> 100 截断
        assertEquals(99, MemoryScore.boosted(95, 4, 100));
        assertEquals(10, MemoryScore.boosted(0, 10, 100));
        assertEquals(100, MemoryScore.boosted(100, 10, 100)); // 已满不再涨
        assertEquals(0, MemoryScore.boosted(-5, 0, 100));      // 异常负权重夹 0
    }

    @Test
    @DisplayName("衰减边界：weight-step 兜底 0（镜像 SQL GREATEST）")
    void decay_clamp() {
        assertEquals(45, MemoryScore.decayed(50, 5));
        assertEquals(0, MemoryScore.decayed(4, 5));    // 不足衰减为 0
        assertEquals(0, MemoryScore.decayed(0, 5));    // 0 保持 0
        assertEquals(95, MemoryScore.decayed(100, 5));
    }
}
