package com.zh.agent.component;

import com.zh.entity.BotState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.*;

/**
 * StateTranslator 单元测试（PLAN §1.12）：11 等级边界 + 疲劳 4 档 + Prompt 无数字铁律
 */
class StateTranslatorTest {

    private final StateTranslator translator = new StateTranslator();

    // ===== 等级边界（0/999/1000/1999/…/9999/10000）=====

    @Test
    @DisplayName("等级边界：每 1000 分一档，10000 封顶 10 级")
    void levelOf_boundaries() {
        assertEquals(0, StateTranslator.levelOf(0));
        assertEquals(0, StateTranslator.levelOf(999));
        assertEquals(1, StateTranslator.levelOf(1000));
        assertEquals(1, StateTranslator.levelOf(1999));
        assertEquals(2, StateTranslator.levelOf(2000));
        assertEquals(5, StateTranslator.levelOf(5999));
        assertEquals(9, StateTranslator.levelOf(9999));
        assertEquals(10, StateTranslator.levelOf(10000));
        // 防御：越界夹取
        assertEquals(0, StateTranslator.levelOf(-50));
        assertEquals(10, StateTranslator.levelOf(99999));
    }

    @Test
    @DisplayName("等级词：11 档标签与 PLAN §1.7 字典一致")
    void levelWords() {
        assertTranslatedContains(0, "厌恶");
        assertTranslatedContains(1500, "礼貌/冷淡");
        assertTranslatedContains(2500, "友好/默契");
        assertTranslatedContains(3500, "熟络");
        assertTranslatedContains(4500, "挚友");
        assertTranslatedContains(5500, "知己");
        assertTranslatedContains(6500, "专属");
        assertTranslatedContains(7500, "羁绊");
        assertTranslatedContains(8500, "灵魂伴侣");
        assertTranslatedContains(9500, "唯一");
        assertTranslatedContains(10000, "永恒");
    }

    private void assertTranslatedContains(int affection, String word) {
        String line = translator.relationLine(affection);
        assertTrue(line.contains(word), "好感度 " + affection + " 应翻译为【" + word + "】，实际：" + line);
    }

    @Test
    @DisplayName("铁律（验收 §1.11-1）：翻译输出不出现任何好感度数字")
    void noNumbersInOutput() {
        BotState s = BotState.builder()
                .daysKnown(3).affection(5500).dayStartAffection(5500)
                .moodValue(50).moodToday("开心").lastActiveDate(LocalDate.now())
                .build();
        String prompt = translator.translate(s, 30);
        assertFalse(prompt.contains("5500"), "不得出现好感度原始分数");
        assertFalse(prompt.matches(".*好感度\\d+.*"), "不得出现好感度数字");
        assertTrue(prompt.contains("知己"));
        assertTrue(prompt.contains("开心"));
    }

    // ===== 疲劳 4 档 =====

    @Test
    @DisplayName("疲劳词：0-19 精神 / 20-49 正常 / 50-74 犯困 / 75+ 睁不开眼")
    void fatigueWords() {
        assertEquals("精神饱满", StateTranslator.fatigueWord(0));
        assertEquals("精神饱满", StateTranslator.fatigueWord(19));
        assertEquals("状态正常", StateTranslator.fatigueWord(20));
        assertEquals("状态正常", StateTranslator.fatigueWord(49));
        assertEquals("有点犯困", StateTranslator.fatigueWord(50));
        assertEquals("有点犯困", StateTranslator.fatigueWord(74));
        assertEquals("困得睁不开眼", StateTranslator.fatigueWord(75));
        assertEquals("困得睁不开眼", StateTranslator.fatigueWord(100));
        assertEquals("未知", StateTranslator.fatigueWord(-1));
    }

    @Test
    @DisplayName("疲劳算式：时段基准 + min(20,消息数/5) - 空闲减扣，夹 [0,100]")
    void computeFatigue_formula() {
        // 凌晨 3 点（基准 80）刚聊 20 条（+20）没休息 → 100 封顶
        assertEquals(100, StateTranslator.computeFatigue(3, 100, 0));
        // 凌晨 0 点（80）+0 消息，空闲 2h（-20）→ 60
        assertEquals(60, StateTranslator.computeFatigue(0, 0, 2));
        // 上午 10 点（25）+0，空闲 ≥2h（-20）→ 5
        assertEquals(5, StateTranslator.computeFatigue(10, 0, 3));
        // 晚上 20 点（40）+ 10 条（+2）→ 42
        assertEquals(42, StateTranslator.computeFatigue(20, 10, 0));
        // 深夜 23 点（65）+ 10 条（+2）→ 67
        assertEquals(67, StateTranslator.computeFatigue(23, 10, 0));
        // 聊 500 条也只加 20：80 + 20 - 20 = 80
        assertEquals(80, StateTranslator.computeFatigue(3, 500, 2));
    }

    @Test
    @DisplayName("translate：疲劳 ≥75 追加犯困语气约束；疲劳 -1 跳过疲劳行")
    void translate_fatigueLine() {
        BotState s = BotState.builder()
                .daysKnown(1).affection(2000).moodValue(50).moodToday("平静")
                .lastActiveDate(LocalDate.now()).build();

        String sleepy = translator.translate(s, 90);
        assertTrue(sleepy.contains("睁不开眼"));
        assertTrue(sleepy.contains("极短"));

        String noFatigue = translator.translate(s, -1);
        assertFalse(noFatigue.contains("精力状态"));
    }
}
