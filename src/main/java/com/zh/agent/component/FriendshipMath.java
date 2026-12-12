package com.zh.agent.component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 相识天数的计算与文案渲染。
 *
 * <p>天数同时对用户展示并参与成就判定，因此首聊时间为空或早于今天时统一返回 -1，
 * 由调用方决定是否展示，避免出现「认识 -3 天」这类脏数据。
 */
public final class FriendshipMath {

    private FriendshipMath() {
    }

    private static final DateTimeFormatter CN_DATE = DateTimeFormatter.ofPattern("yyyy年M月d日");

    public static int daysTogether(LocalDateTime firstChat, LocalDate today) {
        if (firstChat == null || today == null) return -1;
        long days = java.time.temporal.ChronoUnit.DAYS.between(firstChat.toLocalDate(), today);
        // 当天开聊也算第 1 天：返回 0 会让成就判定和文案输出「认识 0 天」。
        return days < 0 ? -1 : (int) Math.max(1, days);
    }

    public static String render(LocalDateTime firstChat, LocalDate today) {
        int days = daysTogether(firstChat, today);
        if (days < 0) return null;
        StringBuilder sb = new StringBuilder("💬 我们第一次聊天是 ")
                .append(firstChat.toLocalDate().format(CN_DATE)).append("，已经认识 ")
                .append(days).append(" 天啦");
        if (days >= 100) {
            sb.append("，破百了喵！谢谢你还愿意陪着我");
        } else if (days >= 30) {
            sb.append("，都满月了呢");
        } else {
            sb.append("。以后也要一直聊下去哦");
        }
        return sb.toString();
    }
}
