package com.zh.agent.component;

import org.springframework.stereotype.Component;

import java.util.Random;

/**
 * 好感度增减的策略中心。
 *
 * <p>把「加减多少」与「是否封顶/触底」收在一处，是为了让所有改动入口共用同一套边界，
 * 避免各调用点各写一份 clamp 导致数值越界或极值行为不一致。
 */
@Component
public class AffectionPolicy {

    public static final int AFFECTION_MIN = 0;
    public static final int AFFECTION_MAX = 10000;

    public enum Kind { NORMAL, EXTREME_PRAISE, EXTREME_INSULT }

    public record ChangeRequest(Kind kind, int delta) {
        public static ChangeRequest normal(int delta) {
            return new ChangeRequest(Kind.NORMAL, delta);
        }
    }

    public record Decision(int newAffection, int newDailyDelta, String newBonusDate,
                           boolean rejected, String reason) {
        static Decision unchanged(int affection, int dailyDelta, String bonusDate, String reason) {
            return new Decision(affection, dailyDelta, bonusDate, true, reason);
        }
    }

    // stepLimit：单条消息最大增减；dailyNormalLimit：当日净增额度；
    // bonusMin/Max：正向暴击取值区间；penalty：负向暴击固定扣分；
    // bonusDailyMax：每日暴击次数；levelJumpLimit：单日最多跳几级。
    public record Cfg(int stepLimit, int dailyNormalLimit, int bonusMin, int bonusMax,
                      int penalty, int bonusDailyMax, int levelJumpLimit) {}

    private final Random random;

    public AffectionPolicy() {
        this(new Random());
    }

    public AffectionPolicy(Random random) {
        this.random = random;
    }

    public Decision decide(int affection, int dayStartAffection, int dailyDelta,
                           String bonusDate, String today, ChangeRequest req, Cfg cfg) {
        String safeBonus = bonusDate == null ? "" : bonusDate;
        int delta = 0;
        int newDailyDelta = dailyDelta;
        String newBonusDate = safeBonus;
        Kind kind = req == null ? Kind.NORMAL : req.kind();

        switch (kind) {
            case NORMAL -> {

                // 两级限制缺一不可：先按单步上限夹住「一次暴涨」，再按当日额度截断「反复刷分」。
                int d = clamp(req.delta(), -cfg.stepLimit(), cfg.stepLimit());

                if (d > 0) {
                    d = Math.min(d, cfg.dailyNormalLimit() - dailyDelta);
                } else if (d < 0) {
                    d = Math.max(d, -cfg.dailyNormalLimit() - dailyDelta);
                }
                delta = d;
                newDailyDelta = dailyDelta + d;
            }
            case EXTREME_PRAISE -> {

                if (cfg.bonusDailyMax() < 1) {
                    return Decision.unchanged(affection, dailyDelta, safeBonus, "正向暴击已禁用");
                }
                // 一天只给一次暴击：否则同一句真心话换个说法就能反复拿分。
                if (today.equals(safeBonus)) {
                    return Decision.unchanged(affection, dailyDelta, safeBonus, "当日正向暴击已用过，拒绝");
                }
                int span = Math.max(0, cfg.bonusMax() - cfg.bonusMin());
                delta = cfg.bonusMin() + (span > 0 ? random.nextInt(span + 1) : 0);
                newBonusDate = today;
            }
            case EXTREME_INSULT -> {

                // 只扣固定罚值、不跟模型给的 delta 走：一句气话不该把好感直接打穿。
                delta = -Math.abs(cfg.penalty());
            }
        }

        int newAffection = clamp(affection + delta, AFFECTION_MIN, AFFECTION_MAX);
        int[] bounds = levelBounds(dayStartAffection, cfg.levelJumpLimit());
        newAffection = clamp(newAffection, bounds[0], bounds[1]);
        return new Decision(newAffection, newDailyDelta, newBonusDate, false, "ok");
    }

    public static int[] levelBounds(int dayStartAffection, int jumpLimit) {
        int level = Math.min(10, Math.max(0, dayStartAffection) / 1000);
        // 一天最多跳 jumpLimit 级：防止一次暴击把关系从「陌生」直接拉到「满级」。
        int lower = Math.max(AFFECTION_MIN, (level - jumpLimit) * 1000);
        int upper = Math.min(AFFECTION_MAX, (level + jumpLimit + 1) * 1000 - 1);
        return new int[]{lower, upper};
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
