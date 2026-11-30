package com.zh.agent.component;

import java.time.LocalDate;
import java.util.List;
import java.util.Random;

/**
 * 「今天吃什么」抽选（§15 趣味小指令，纯函数·铁律⑤配单测）。
 * <p>
 * seed = userId + 日期 + 重摇次数 → 同一人同天同一问恒同答案，
 * 用户说"换一个"时 attempt+1 换一家。名单来自 bot-config.json（铁律②），
 * 空名单返回 null（降级死命令：调用方不消费消息，自然回落 AI 聊天）。
 */
public final class FoodPicker {

    private FoodPicker() {
    }

    /**
     * 从候选名单抽一个。
     *
     * @param list    候选名单（允许含空串/纯空白项，自动忽略）
     * @param attempt 重摇次数：0=第一次问，1=换一次，依此类推
     * @return 抽中的项；名单为空/全是空白项时返回 null
     */
    public static String pick(List<String> list, long userId, LocalDate date, int attempt) {
        List<String> valid = validOf(list);
        if (valid.isEmpty()) return null;
        Random r = new Random(userId * 1_000_003L + date.toEpochDay() * 31L + attempt);
        return valid.get(r.nextInt(valid.size()));
    }

    private static List<String> validOf(List<String> list) {
        if (list == null) return List.of();
        return list.stream().filter(s -> s != null && !s.isBlank()).map(String::trim).toList();
    }
}
