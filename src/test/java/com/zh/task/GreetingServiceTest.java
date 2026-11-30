package com.zh.task;

import com.zh.task.GreetingService.GreetSlot;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * GreetingService 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class GreetingServiceTest {

    @Test
    void jittered_keepsMorningInWindowAndNightBeforeMidnight() {
        assertEquals(LocalTime.of(8, 0), GreetingService.jittered(LocalTime.of(9, 0), -60));
        assertEquals(LocalTime.of(10, 0), GreetingService.jittered(LocalTime.of(9, 0), 60));
        assertEquals(LocalTime.of(22, 0), GreetingService.jittered(LocalTime.of(23, 0), -60));
        assertEquals(LocalTime.of(23, 59), GreetingService.jittered(LocalTime.of(23, 0), 60));
    }

    @Test
    void parseSchedule_twoSlots() {
        List<GreetSlot> slots = GreetingService.parseSchedule("09:00=早安呀|23:00=晚安");
        assertEquals(2, slots.size());
        assertEquals(LocalTime.of(9, 0), slots.get(0).time());
        assertEquals("早安呀", slots.get(0).text());
        assertEquals(LocalTime.of(23, 0), slots.get(1).time());
        assertEquals("晚安", slots.get(1).text());
    }

    @Test
    void parseSchedule_ignoresInvalidSegments() {

        List<GreetSlot> slots = GreetingService.parseSchedule("25:00=不可能|早安=没时刻|09:00=|07:30=起床啦|");
        assertEquals(1, slots.size());
        assertEquals(LocalTime.of(7, 30), slots.get(0).time());
        assertEquals("起床啦", slots.get(0).text());
    }

    @Test
    void parseSchedule_blankOrNullReturnsEmpty() {
        assertTrue(GreetingService.parseSchedule(null).isEmpty());
        assertTrue(GreetingService.parseSchedule("").isEmpty());
        assertTrue(GreetingService.parseSchedule("   ").isEmpty());
        assertTrue(GreetingService.parseSchedule("垃圾输入").isEmpty());
    }

    @Test
    void parseSchedule_textWithEqualsSign() {

        List<GreetSlot> slots = GreetingService.parseSchedule("09:00=早安=元气");
        assertEquals(1, slots.size());
        assertEquals("早安=元气", slots.get(0).text());
    }

    @Test
    void matchSlot_hitsCurrentMinute() {
        List<GreetSlot> slots = GreetingService.parseSchedule("09:00=早安|23:00=晚安");
        GreetSlot hit = GreetingService.matchSlot(slots, LocalTime.of(9, 0, 30));
        assertEquals("早安", hit.text());
        assertNull(GreetingService.matchSlot(slots, LocalTime.of(9, 1, 0)));
        assertNull(GreetingService.matchSlot(slots, LocalTime.of(12, 0, 0)));
    }

    @Test
    void sentKey_containsDateAndMinute() {
        GreetSlot slot = new GreetSlot(LocalTime.of(23, 0), "晚安");
        String key = GreetingService.sentKey(LocalDate.of(2026, 11, 7), slot);
        assertEquals("bot:state:greet:sent:20261107:2300", key);
        assertTrue(key.startsWith(GreetingService.SENT_KEY_PREFIX));
    }
}
