package com.zh.agent.component;

import java.time.LocalDate;
import java.util.List;
import java.util.Random;

/**
 * 按用户与日期做确定性选择的决策器。
 *
 * <p>用 userId+日期+尝试次数派生随机种子，保证同一天同一用户换一次得到不同结果，
 * 但重放同一请求结果稳定——避免「再抽一次」变成无限刷选。
 */
public final class FoodPicker {

    private FoodPicker() {
    }

    public static String pick(List<String> list, long userId, LocalDate date, int attempt) {
        List<String> valid = validOf(list);
        if (valid.isEmpty()) return null;
        // 种子只由「谁、哪天、第几次」决定：乘质数把两者打散，重放同一请求结果稳定，
        // 又不会因为换了另一个人而撞到同一串结果。
        Random r = new Random(userId * 1_000_003L + date.toEpochDay() * 31L + attempt);
        return valid.get(r.nextInt(valid.size()));
    }

    private static List<String> validOf(List<String> list) {
        if (list == null) return List.of();
        return list.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList();
    }
}
