package com.zh.task;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 回忆杀编排层纯逻辑单测（§16·铁律⑤）：天数 clamp/去重/排序。 */
class FlashbackServiceTest {

    @Test
    void clampDaysFiltersSortsDedupes() {
        assertEquals(List.of(30, 100, 365),
                FlashbackService.clampDays(List.of(365, 30, 100)));
        assertEquals(List.of(30, 365),
                FlashbackService.clampDays(List.of(30, 365, 30)));
        assertEquals(List.of(1, 3650),
                FlashbackService.clampDays(List.of(0, 1, 3651, 3650, -5)));  // 越界剔除
        assertTrue(FlashbackService.clampDays(null).isEmpty());
        assertTrue(FlashbackService.clampDays(List.of()).isEmpty());
        assertTrue(FlashbackService.clampDays(java.util.Arrays.asList(null, 9999)).isEmpty()); // null 与超界全剔
    }
}
