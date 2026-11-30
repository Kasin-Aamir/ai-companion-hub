package com.zh.agent.component;

import org.springframework.stereotype.Component;

import java.util.Random;

/**
 * 万级好感度状态机纯函数（P1，PLAN §1.2 / §1.5）
 * <p>
 * 四条规则，独立结算、互不干扰：
 * <ul>
 *   <li><b>R1 单次日常幅度</b>：每条消息 ±stepLimit（默认 ±5），受 R2 剩余额度约束</li>
 *   <li><b>R2 日常每日死锁</b>：当天日常净累计锁死在 ±dailyNormalLimit（默认 ±100）内</li>
 *   <li><b>R3 极端暴击</b>：正向 +bonusMin~bonusMax（每天限 1 次，bonus_date 防刷）；
 *       负向 -penalty 不限次数。完全无视 R2，不占用日常额度</li>
 *   <li><b>R4 每日越级锁</b>：相对 dayStartAffection 起始等级最多 ±levelJumpLimit 级，
 *       凌驾 R1~R3，最后统一截断；正向侧实际永不触发（单日最大 +500+100=600&lt;1000），
 *       只在连续负向暴击时兜底——负向保留真实破坏力是刻意设计</li>
 * </ul>
 * 结算顺序：R1/R2（日常）或 R3（极端）→ R4 截断 → 写入。
 * R4 截断后<b>不回头修改</b> R2 的日常累计值。
 * 规则全部在本纯函数内实现以便单测；Redis 只做 CAS 乐观锁写入，不做规则判断。
 */
@Component
public class AffectionPolicy {

    public static final int AFFECTION_MIN = 0;
    public static final int AFFECTION_MAX = 10000;

    /** 变更通道：日常 / 正向暴击 / 负向暴击 */
    public enum Kind { NORMAL, EXTREME_PRAISE, EXTREME_INSULT }

    /** kind + 模型给的原始 delta（EXTREME 通道忽略 delta，由策略在区间内随机） */
    public record ChangeRequest(Kind kind, int delta) {
        public static ChangeRequest normal(int delta) {
            return new ChangeRequest(Kind.NORMAL, delta);
        }
    }

    /** 结算结果：rejected=true 时全部状态不变（reason 仅供日志） */
    public record Decision(int newAffection, int newDailyDelta, String newBonusDate,
                           boolean rejected, String reason) {
        static Decision unchanged(int affection, int dailyDelta, String bonusDate, String reason) {
            return new Decision(affection, dailyDelta, bonusDate, true, reason);
        }
    }

    /** 运行时可热更新的规则参数（来自 bot-config.json，PLAN §1.8） */
    public record Cfg(int stepLimit, int dailyNormalLimit, int bonusMin, int bonusMax,
                      int penalty, int bonusDailyMax, int levelJumpLimit) {}

    private final Random random;

    public AffectionPolicy() {
        this(new Random());
    }

    /** 测试可注入固定种子 Random，让暴击区间可复现 */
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
                // R1：单次日常幅度 ±stepLimit
                int d = clamp(req.delta(), -cfg.stepLimit(), cfg.stepLimit());
                // R2：当天日常净累计锁死在 ±dailyNormalLimit 内（已满则本次 0 且 dailyDelta 不变）
                if (d > 0) {
                    d = Math.min(d, cfg.dailyNormalLimit() - dailyDelta);
                } else if (d < 0) {
                    d = Math.max(d, -cfg.dailyNormalLimit() - dailyDelta);
                }
                delta = d;
                newDailyDelta = dailyDelta + d;
            }
            case EXTREME_PRAISE -> {
                // R3 正向防刷：bonus_date 单日期标记，当天用过即拒（bonusDailyMax>1 需计数器，按定稿 1 次/天实现）
                if (cfg.bonusDailyMax() < 1) {
                    return Decision.unchanged(affection, dailyDelta, safeBonus, "正向暴击已禁用");
                }
                if (today.equals(safeBonus)) {
                    return Decision.unchanged(affection, dailyDelta, safeBonus, "当日正向暴击已用过，拒绝");
                }
                int span = Math.max(0, cfg.bonusMax() - cfg.bonusMin());
                delta = cfg.bonusMin() + (span > 0 ? random.nextInt(span + 1) : 0);
                newBonusDate = today; // R3 独立记账：dailyDelta 不动，日常额度不被占用
            }
            case EXTREME_INSULT -> {
                // R3 负向：不限次数、不占日常额度、不动防刷标记，靠 R4 兜底
                delta = -Math.abs(cfg.penalty());
            }
        }

        // R4：每日越级锁，最后统一截断（不回改 newDailyDelta）
        int newAffection = clamp(affection + delta, AFFECTION_MIN, AFFECTION_MAX);
        int[] bounds = levelBounds(dayStartAffection, cfg.levelJumpLimit());
        newAffection = clamp(newAffection, bounds[0], bounds[1]);
        return new Decision(newAffection, newDailyDelta, newBonusDate, false, "ok");
    }

    /**
     * R4 区间：L0 = min(10, dayStart/1000)；
     * 下界 max(0, (L0-jump)*1000)；上界 min(10000, (L0+jump+1)*1000 - 1)。
     * 自检：起点 2000(L2)→[1000,3999]；起点 50(L0)→[0,1999]；起点 10000(L10)→[9000,10000]。
     */
    public static int[] levelBounds(int dayStartAffection, int jumpLimit) {
        int level = Math.min(10, Math.max(0, dayStartAffection) / 1000);
        int lower = Math.max(AFFECTION_MIN, (level - jumpLimit) * 1000);
        int upper = Math.min(AFFECTION_MAX, (level + jumpLimit + 1) * 1000 - 1);
        return new int[]{lower, upper};
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }
}
