package com.zh.agent.component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 「我们认识多久了」（§16 回忆杀家族，纯函数·铁律⑤配单测）。
 * 从 chat_log 最早一条消息算相识天数并渲染文案。无 IO、无状态、不依赖 Spring。
 */
public final class FriendshipMath {

    private FriendshipMath() {
    }

    private static final DateTimeFormatter CN_DATE = DateTimeFormatter.ofPattern("yyyy年M月d日");

    /**
     * 相识天数：首聊日期（按自然日）到今天的天数，最低 1（当天认识当天问也算 1 天）。
     * firstChat 为 null（无记录）返回 -1，调用方回落 LLM。
     */
    public static int daysTogether(LocalDateTime firstChat, LocalDate today) {
        if (firstChat == null || today == null) return -1;
        long days = java.time.temporal.ChronoUnit.DAYS.between(firstChat.toLocalDate(), today);
        return days < 0 ? -1 : (int) Math.max(1, days);
    }

    /** 渲染文案；无记录返回 null（调用方回落 LLM） */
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
