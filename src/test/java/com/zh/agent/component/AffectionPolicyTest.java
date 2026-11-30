package com.zh.agent.component;

import com.zh.agent.component.AffectionPolicy.Cfg;
import com.zh.agent.component.AffectionPolicy.ChangeRequest;
import com.zh.agent.component.AffectionPolicy.Decision;
import com.zh.agent.component.AffectionPolicy.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

/**
 * AffectionPolicy 纯函数单测（PLAN §1.12）：不依赖 Redis，R1~R4 全覆盖
 */
class AffectionPolicyTest {

    private static final String TODAY = "2026-11-01";
    private static final String YESTERDAY = "2026-10-31";
    private static final Cfg CFG = new Cfg(5, 100, 300, 500, 300, 1, 1);

    private AffectionPolicy policy;

    @BeforeEach
    void setUp() {
        // 固定种子 → 暴击值可复现（bonusMin=300）
        policy = new AffectionPolicy(new Random(42));
    }

    private Decision decide(int affection, int dayStart, int dailyDelta, String bonusDate, ChangeRequest req) {
        return policy.decide(affection, dayStart, dailyDelta, bonusDate, TODAY, req, CFG);
    }

    // ===== R1：单次日常幅度 =====

    @Test
    @DisplayName("R1：+5 通过、+6 截断为 +5、-5 通过")
    void r1_stepLimit() {
        assertEquals(2005, decide(2000, 2000, 0, "", ChangeRequest.normal(5)).newAffection());
        assertEquals(2005, decide(2000, 2000, 0, "", ChangeRequest.normal(6)).newAffection()); // 6 → 5
        assertEquals(1995, decide(2000, 2000, 0, "", ChangeRequest.normal(-5)).newAffection());
    }

    // ===== R2：日常每日死锁 =====

    @Test
    @DisplayName("R2：当天已 +98 再 +5 → 实际只 +2")
    void r2_dailyLimit_partial() {
        Decision d = decide(2000, 2000, 98, "", ChangeRequest.normal(5));
        assertEquals(2002, d.newAffection());
        assertEquals(100, d.newDailyDelta());
    }

    @Test
    @DisplayName("R2：已 +100 再 +5 → 实际 +0 且 dailyDelta 不变")
    void r2_dailyLimit_exhausted() {
        Decision d = decide(2000, 2000, 100, "", ChangeRequest.normal(5));
        assertEquals(2000, d.newAffection());
        assertEquals(100, d.newDailyDelta());
    }

    @Test
    @DisplayName("R2：负向同样受限，-100 之后再 -5 无效")
    void r2_dailyLimit_negative() {
        Decision d = decide(2000, 2000, -100, "", ChangeRequest.normal(-5));
        assertEquals(2000, d.newAffection());
        assertEquals(-100, d.newDailyDelta());
    }

    // ===== R3：极端暴击 =====

    @Test
    @DisplayName("R3 防刷：同日第二次 praise 被拒（状态不变）")
    void r3_praise_sameDayRejected() {
        Decision d = decide(2000, 2000, 0, TODAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0));
        assertTrue(d.rejected());
        assertEquals(2000, d.newAffection());
    }

    @Test
    @DisplayName("R3 防刷：跨日 praise 恢复（bonus_date 是昨天），落在 [300,500] 区间")
    void r3_praise_nextDayAllowed() {
        Decision d = decide(2000, 2000, 0, YESTERDAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0));
        assertFalse(d.rejected());
        assertTrue(d.newAffection() >= 2000 + 300 && d.newAffection() <= 2000 + 500,
                "暴击值应落在 [300,500]，实际 +" + (d.newAffection() - 2000));
        assertEquals(TODAY, d.newBonusDate());
    }

    @Test
    @DisplayName("R3 独立性：praise 后 dailyDelta 不变，日常额度不被占用")
    void r3_praise_dailyDeltaUntouched() {
        Decision d = decide(2000, 2000, 50, YESTERDAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0));
        assertEquals(50, d.newDailyDelta());
    }

    @Test
    @DisplayName("R3：insult 无次数限制（bonus_date 已是今天也能扣）且不动防刷标记")
    void r3_insult_unlimited() {
        Decision first = decide(2000, 2000, 0, TODAY, new ChangeRequest(Kind.EXTREME_INSULT, 0));
        assertEquals(1700, first.newAffection());
        assertEquals(TODAY, first.newBonusDate()); // 防刷标记不被负向改动

        Decision second = decide(1700, 2000, 0, TODAY, new ChangeRequest(Kind.EXTREME_INSULT, 0));
        assertEquals(1400, second.newAffection());
    }

    @Test
    @DisplayName("R3 独立性：insult 后 dailyDelta 不变")
    void r3_insult_dailyDeltaUntouched() {
        Decision d = decide(2000, 2000, -30, "", new ChangeRequest(Kind.EXTREME_INSULT, 0));
        assertEquals(-30, d.newDailyDelta());
    }

    @Test
    @DisplayName("R3：bonusDailyMax=0 时 praise 禁用")
    void r3_praise_disabled() {
        Cfg cfg = new Cfg(5, 100, 300, 500, 300, 0, 1);
        Decision d = policy.decide(2000, 2000, 0, "", TODAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0), cfg);
        assertTrue(d.rejected());
    }

    // ===== R4：每日越级锁 =====

    @Test
    @DisplayName("R4：起点 2000 连续 insult → 收敛到 1000（一天最多掉 1 级）")
    void r4_insult_convergesToNextLevel() {
        int affection = 2000;
        for (int i = 0; i < 10; i++) {
            Decision d = decide(affection, 2000, 0, "", new ChangeRequest(Kind.EXTREME_INSULT, 0));
            affection = d.newAffection();
        }
        assertEquals(1000, affection);
    }

    @Test
    @DisplayName("R4：起点 50 连续 praise（模拟跨天）→ 收敛到 1999（不会越过 0 级上界）")
    void r4_praise_convergesToUpperBound() {
        int affection = 50;
        for (int day = 0; day < 20; day++) {
            // 每轮模拟新的一天：bonus_date 清空，dayStart 仍是 50（0 级，上界 1999）
            Decision d = decide(affection, 50, 0, "", new ChangeRequest(Kind.EXTREME_PRAISE, 0));
            if (d.rejected()) break;
            affection = d.newAffection();
        }
        assertEquals(1999, affection);
    }

    @Test
    @DisplayName("R4 边界自检：起点 2000(L2)→[1000,3999]；起点 50(L0)→[0,1999]；起点 10000(L10)→[9000,10000]")
    void r4_levelBounds() {
        assertArrayEquals(new int[]{1000, 3999}, AffectionPolicy.levelBounds(2000, 1));
        assertArrayEquals(new int[]{0, 1999}, AffectionPolicy.levelBounds(50, 1));
        assertArrayEquals(new int[]{9000, 10000}, AffectionPolicy.levelBounds(10000, 1));
    }

    // ===== 组合 =====

    @Test
    @DisplayName("组合：同日 praise + 日常 +5×N（R2 累积记账）→ 最终值不超过 R4 上界 3999")
    void combo_praiseThenDaily() {
        // 先跨日 praise 一次
        Decision praise = decide(2000, 2000, 0, YESTERDAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0));
        int affection = praise.newAffection();

        // 再走日常通道：dailyDelta 必须用上次 Decision 的累积值（R2 才会真正记账）
        int dailyDelta = 0;
        for (int i = 0; i < 40; i++) {
            Decision d = decide(affection, 2000, dailyDelta, "", ChangeRequest.normal(5));
            if (d.newAffection() == affection) break; // R2 满，+0
            affection = d.newAffection();
            dailyDelta = d.newDailyDelta();
        }
        assertTrue(affection <= 3999, "不得越过 R4 上界，实际 " + affection);
        assertTrue(affection >= 2000 + 300, "praise 至少 +300");
        assertEquals(100, dailyDelta, "praise 不占日常额度，日常仍可走满 ±100");
        // 总账：praise(≤500) + 日常(≤100) → 上界 2600
        assertTrue(affection <= 2000 + 500 + 100);
    }

    @Test
    @DisplayName("总分边界：好感度永远夹在 [0,10000]")
    void bounds_global() {
        Decision d1 = decide(0, 0, -100, "", new ChangeRequest(Kind.EXTREME_INSULT, 0));
        assertEquals(0, d1.newAffection());
        Decision d2 = decide(10000, 10000, 0, YESTERDAY, new ChangeRequest(Kind.EXTREME_PRAISE, 0));
        assertEquals(10000, d2.newAffection());
    }
}
