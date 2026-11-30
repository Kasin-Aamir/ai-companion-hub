package com.zh.agent.component;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FoodPicker 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class FoodPickerTest {

    private static final LocalDate D = LocalDate.of(2026, 11, 6);
    private static final List<String> MENU = List.of("麻辣烫", "火锅", "拉面", "黄焖鸡", "汉堡", "炒饭", "饺子");

    @Test
    void 空名单与空白项降级为null() {
        assertNull(FoodPicker.pick(null, 1L, D, 0));
        assertNull(FoodPicker.pick(List.of(), 1L, D, 0));
        assertNull(FoodPicker.pick(Arrays.asList("  ", "", "\t"), 1L, D, 0));
    }

    @Test
    void 同人同天同问恒同答案() {
        for (int i = 0; i < 5; i++) {
            assertEquals(FoodPicker.pick(MENU, 99L, D, 0), FoodPicker.pick(MENU, 99L, D, 0));
        }
    }

    @Test
    void 结果一定在名单内且自动去空白() {
        List<String> dirty = Arrays.asList(" 火锅 ", null, "", "拉面");
        for (long user = 1; user <= 30; user++) {
            String pick = FoodPicker.pick(dirty, user, D, 0);
            assertTrue(pick.equals("火锅") || pick.equals("拉面"), "抽到脏项: " + pick);
        }
    }

    @Test
    void 重摇attempt会换出不同选项() {
        Set<String> seen = new HashSet<>();
        for (int attempt = 0; attempt < 10; attempt++) {
            seen.add(FoodPicker.pick(MENU, 8L, D, attempt));
        }
        assertTrue(seen.size() >= 2, "10 次重摇应出现多种结果: " + seen.size());
    }

    @Test
    void 单项名单永远返回该项() {
        assertEquals("饺子", FoodPicker.pick(List.of("饺子"), 5L, D, 7));
    }
}
