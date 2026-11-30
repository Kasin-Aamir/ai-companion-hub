package com.zh.agent.component;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 记忆综合分纯函数（P2，PLAN §2.3 / §2.8）
 * <p>
 * 公式与 {@code MemoryService} 检索 SQL 里的 ORDER BY 表达式严格一致：
 * <pre>
 * score = weight + importance * 5 - daysSinceAccess * 2
 * daysSinceAccess = DATEDIFF(NOW(), COALESCE(last_access_time, created_at))
 * </pre>
 * 抽成纯函数的目的（对齐 AffectionPolicy 的做法）：把 SQL 无法单测的公式语义在 Java 侧锁定，
 * DB 侧行为（排序/强化/衰减）由人工环境回归，两者靠本类单测 + SQL 注释互相校验。
 * <p>
 * 三个边界也在此集中（与 mapper SQL 里的 LEAST / GREATEST 镜像）：
 * <ul>
 *   <li>强化：{@code weight + step} 封顶 {@code max}，不低于 0（SQL LEAST）；</li>
 *   <li>衰减：{@code weight - step} 兜底 0（SQL GREATEST）；</li>
 *   <li>从未被召回的记忆（lastAccessTime=null）用 created_at 计算闲置天数。</li>
 * </ul>
 */
public final class MemoryScore {

    /** DDL 与 memoryWeightInit 的默认权重（bot_memory.weight DEFAULT 50） */
    public static final int WEIGHT_DEFAULT = 50;
    /** importance 缺省档（与 MemoryService.clampImportance 兜底一致） */
    public static final int IMPORTANCE_DEFAULT = 3;

    private MemoryScore() {
    }

    /**
     * 综合分：weight + importance*5 - days*2。
     *
     * @param weight         记忆权重，null 按 DDL 默认 50（老数据/未 SELECT 列时）
     * @param importance     重要度 1-5，null 按 3
     * @param daysSinceAccess 距上次被召回的天数（COALESCE 后的值），null 视为 0 天
     */
    public static int of(Integer weight, Integer importance, Long daysSinceAccess) {
        int w = weight == null ? WEIGHT_DEFAULT : Math.max(0, weight);
        int imp = importance == null ? IMPORTANCE_DEFAULT : Math.max(1, Math.min(5, importance));
        long days = daysSinceAccess == null ? 0L : Math.max(0, daysSinceAccess);
        return (int) (w + imp * 5L - days * 2L);
    }

    /**
     * 闲置天数（对应 SQL COALESCE(last_access_time, created_at) 再 DATEDIFF(NOW(), ...)）：
     * 从未被召回（lastAccessTime=null）用 createdAt 兜底，两者皆 null 返回 0。
     * 按"日历天"计算，与 MySQL DATEDIFF 的日期差语义一致。
     */
    public static long daysSince(LocalDateTime lastAccessTime, LocalDateTime createdAt, LocalDateTime now) {
        LocalDateTime ref = lastAccessTime != null ? lastAccessTime : createdAt;
        if (ref == null || now == null) {
            return 0;
        }
        return Math.max(0, ChronoUnit.DAYS.between(ref.toLocalDate(), now.toLocalDate()));
    }

    /** 强化边界：weight+step 封顶 max、不低于 0（镜像 mapper SQL 的 LEAST(weight+step, max)） */
    public static int boosted(int weight, int step, int max) {
        return Math.min(Math.max(weight, 0) + step, max);
    }

    /** 衰减边界：weight-step 兜底 0（镜像 mapper SQL 的 GREATEST(weight-step, 0)） */
    public static int decayed(int weight, int step) {
        return Math.max(weight - step, 0);
    }
}
