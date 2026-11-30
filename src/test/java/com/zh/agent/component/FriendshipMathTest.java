package com.zh.agent.component;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FriendshipMath 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class FriendshipMathTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 6);

    @Test
    void daysTogetherCountsNaturalDays() {
        assertEquals(1, FriendshipMath.daysTogether(TODAY.atTime(9, 0), TODAY));
        assertEquals(20, FriendshipMath.daysTogether(TODAY.minusDays(20).atTime(13, 29), TODAY));
        assertEquals(-1, FriendshipMath.daysTogether(null, TODAY));
        assertEquals(-1, FriendshipMath.daysTogether(TODAY.atTime(9, 0), null));
    }

    @Test
    void renderMilestonesAndNull() {
        assertTrue(FriendshipMath.render(TODAY.minusDays(3).atTime(10, 0), TODAY).contains("已经认识 3 天啦"));
        assertTrue(FriendshipMath.render(TODAY.minusDays(30).atTime(10, 0), TODAY).contains("满月"));
        assertTrue(FriendshipMath.render(TODAY.minusDays(120).atTime(10, 0), TODAY).contains("破百"));
        assertNull(FriendshipMath.render(null, TODAY));

        assertTrue(FriendshipMath.render(LocalDateTime.of(2026, 10, 17, 13, 29), TODAY).contains("2026年10月17日"));
    }
}
