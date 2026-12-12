package com.zh.agent.component;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 记忆权重的打分与衰减。
 *
 * <p>权重由基础分、重要度与「多久没被召回」共同决定，目的是让长期不提的记忆自然沉底，
 * 而不必依赖定时清理任务删除数据。
 */
public final class MemoryScore {

    public static final int WEIGHT_DEFAULT = 50;

    public static final int IMPORTANCE_DEFAULT = 3;

    private MemoryScore() {
    }

    public static int of(Integer weight, Integer importance, Long daysSinceAccess) {
        int w = weight == null ? WEIGHT_DEFAULT : Math.max(0, weight);
        int imp = importance == null ? IMPORTANCE_DEFAULT : Math.max(1, Math.min(5, importance));
        long days = daysSinceAccess == null ? 0L : Math.max(0, daysSinceAccess);
        // 重要度每级折 5 分、闲置每天扣 2 分：让「重要但久未提及」仍压得住近期闲话，
        // 沉底是自然发生的，不需要定时任务去删。
        return (int) (w + imp * 5L - days * 2L);
    }

    public static long daysSince(LocalDateTime lastAccessTime, LocalDateTime createdAt, LocalDateTime now) {
        // 从未召回的记忆按创建时间起算，否则新记忆会被当成「放了很久没用」直接沉底。
        LocalDateTime ref = lastAccessTime != null ? lastAccessTime : createdAt;
        if (ref == null || now == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(ref.toLocalDate(), now.toLocalDate()));
    }

    public static int boosted(int weight, int step, int max) {
        return Math.min(Math.max(weight, 0) + step, max);
    }

    public static int decayed(int weight, int step) {
        return Math.max(weight - step, 0);
    }
}
