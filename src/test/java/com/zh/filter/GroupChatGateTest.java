package com.zh.filter;

import com.zh.config.QQBotProperties;
import com.zh.dto.ChatSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 群聊拦截闸门单测（铁律⑤：纯逻辑必配单测，2026-11-05 补齐）。
 * 不依赖 Spring/Redis，随机接茬概率用注入配置的边界值（0/100）做确定性验证。
 */
class GroupChatGateTest {

    private final QQBotProperties bot = new QQBotProperties();

    private GroupChatGate.KeywordGate gate() {
        return new GroupChatGate.KeywordGate(bot);
    }

    @Test
    @DisplayName("私聊永远放行，不看关键词")
    void privateAlwaysPasses() {
        bot.setGroupProactiveChance(0); // 概率归零也不该拦私聊
        assertTrue(gate().shouldReply(ChatSession.ofPrivate(123L), "随便聊聊"));
    }

    @Test
    @DisplayName("被 @ 点名必回应")
    void atMentionAlwaysPasses() {
        bot.setGroupProactiveChance(0);
        assertTrue(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "[CQ:at,qq=100000001] 在吗"));
    }

    @Test
    @DisplayName("唤醒词命中放行")
    void keywordPasses() {
        bot.setGroupTriggerKeywords(List.of("幽幽", "小幽"));
        assertTrue(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "幽幽出来玩"));
        assertTrue(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "今天小幽干嘛了"));
    }

    @Test
    @DisplayName("唤醒词空白串不算命中")
    void blankKeywordIgnored() {
        bot.setGroupTriggerKeywords(List.of("  ", ""));
        bot.setGroupProactiveChance(0);
        assertFalse(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "  "));
    }

    @Test
    @DisplayName("概率 100% 时未命中也放行")
    void chance100AlwaysPasses() {
        bot.setGroupTriggerKeywords(List.of("幽幽"));
        bot.setGroupProactiveChance(100);
        assertTrue(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "今天天气真不错"));
    }

    @Test
    @DisplayName("概率 0% 时未命中一律拦截")
    void chance0AlwaysBlocks() {
        bot.setGroupTriggerKeywords(List.of("幽幽"));
        bot.setGroupProactiveChance(0);
        assertFalse(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "今天天气真不错"));
    }
}
