package com.zh.filter;

import com.zh.config.QQBotProperties;
import com.zh.dto.ChatSession;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * GroupChatGate 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class GroupChatGateTest {

    private final QQBotProperties bot = new QQBotProperties();

    private GroupChatGate.KeywordGate gate() {
        return new GroupChatGate.KeywordGate(bot);
    }

    @Test
    @DisplayName("私聊永远放行，不看关键词")
    void privateAlwaysPasses() {
        assertTrue(gate().shouldReply(ChatSession.ofPrivate(123L), "随便聊聊"));
    }

    @Test
    @DisplayName("被 @ 点名必回应")
    void atMentionAlwaysPasses() {
        assertTrue(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "[CQ:at,qq=123456789] 在吗"));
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
        assertFalse(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "  "));
    }

    @Test
    @DisplayName("既没 @ 也没命中唤醒词时一律拦截")
    void unmatchedGroupMessageBlocked() {
        bot.setGroupTriggerKeywords(List.of("幽幽"));
        assertFalse(gate().shouldReply(ChatSession.ofGroup(666L, 123L), "今天天气真不错"));
    }
}