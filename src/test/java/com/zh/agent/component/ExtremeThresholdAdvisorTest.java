package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * ExtremeThresholdAdvisor 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class ExtremeThresholdAdvisorTest {

    private static String advise(int fatigue, int moodValue, int affection,
                                 boolean bonusUsedToday, int hour, int gapDays) {
        return ExtremeThresholdAdvisor.advise(fatigue, moodValue, affection, bonusUsedToday, hour, gapDays);
    }

    @Test
    @DisplayName("普通白天状态 → 无适用规则返回空串")
    void normalDayEmpty() {
        assertEquals("", advise(25, 60, 2000, false, 14, 1));
    }

    @Test
    @DisplayName("正向暴击额度已用 → 提示今天不再触发 praise")
    void bonusUsedBlock() {
        String out = advise(25, 60, 2000, true, 14, 1);
        assertTrue(out.contains("被深深打动过一次"));
        assertTrue(out.contains("praise 写 null"));
        assertFalse(out.contains("深夜防线"), "白天非深夜不应出现深夜放宽行");
    }

    @Test
    @DisplayName("深夜困倦：insult 封闸但 praise 放宽（深夜 Emo 人性）")
    void sleepyDeepNightAsymmetric() {
        String out = advise(80, 60, 2000, false, 2, 1);
        assertTrue(out.contains("懒得吵架"));
        assertTrue(out.contains("insult 写 null"));
        assertTrue(out.contains("深夜防线最低"), "深夜困倦时 praise 放宽必须仍然生效（0-6 点疲劳基准 80，全封会让深夜放宽变死代码）");
    }

    @Test
    @DisplayName("白天困瘫全封闸 → 无任何放宽规则")
    void fatigueShutdownSuppressesBoosts() {
        String out = advise(80, 60, 9000, false, 14, 5);
        assertTrue(out.contains("困得睁不开眼"));
        assertTrue(out.contains("extreme 一律写 null"));
        assertFalse(out.contains("关系已经很深"));
        assertFalse(out.contains("久别重逢"));
        assertFalse(out.contains("炸毛"));
    }

    @Test
    @DisplayName("深夜放宽 praise：23 点与 2 点命中，中午与 7 点不命中")
    void deepNightBoost() {
        assertTrue(advise(25, 60, 2000, false, 23, 1).contains("深夜防线"));
        assertTrue(advise(25, 60, 2000, false, 2, 1).contains("深夜防线"));
        assertFalse(advise(25, 60, 2000, false, 12, 1).contains("深夜防线"));
        assertFalse(advise(25, 60, 2000, false, 6, 1).contains("深夜防线"), "NIGHT_END=6 是开区间，6 点整不算深夜");
    }

    @Test
    @DisplayName("羁绊级好感放宽 praise，低好感不放宽")
    void affectionBoost() {
        assertTrue(advise(25, 60, 7000, false, 14, 1).contains("关系已经很深"));
        assertTrue(advise(25, 60, 10000, false, 14, 1).contains("关系已经很深"));
        assertFalse(advise(25, 60, 6999, false, 14, 1).contains("关系已经很深"));
    }

    @Test
    @DisplayName("烦躁档心情放宽 insult，心情好不放宽")
    void moodIrritatedBoost() {
        assertTrue(advise(25, 30, 2000, false, 14, 1).contains("炸毛"));
        assertTrue(advise(25, 0, 2000, false, 14, 1).contains("炸毛"));
        assertFalse(advise(25, 31, 2000, false, 14, 1).contains("炸毛"));
    }

    @Test
    @DisplayName("久别重逢放宽，日常不放宽")
    void reunionBoost() {
        assertTrue(advise(25, 60, 2000, false, 14, 3).contains("久别重逢"));
        assertFalse(advise(25, 60, 2000, false, 14, 2).contains("久别重逢"));
    }

    @Test
    @DisplayName("多规则叠加：额度封顶 + 烦躁 + 深夜全部呈现")
    void composition() {
        String out = advise(40, 20, 2000, true, 23, 1);
        assertTrue(out.contains("被深深打动过一次"));
        assertTrue(out.contains("炸毛"));
        assertTrue(out.contains("深夜防线"));
        assertTrue(out.startsWith("\n【情绪阈值】"));
    }

    @Test
    @DisplayName("疲劳未知(-1) 不封闸不误伤")
    void fatigueUnknownSkipsRule() {
        String out = advise(-1, 60, 2000, false, 14, 1);
        assertFalse(out.contains("困得睁不开眼"));
        assertEquals("", advise(-1, 60, 2000, false, 14, 1));
    }

    @Test
    @DisplayName("装配降级：状态层异常返回空串，绝不抛出")
    void adviseForDegradesOnException() {
        com.zh.state.StateManager sm = Mockito.mock(com.zh.state.StateManager.class);
        Mockito.when(sm.snapshot(1L)).thenThrow(new RuntimeException("redis down"));
        ExtremeThresholdAdvisor advisor = new ExtremeThresholdAdvisor(sm);
        assertEquals("", advisor.adviseFor(1L, 0));
    }
}
