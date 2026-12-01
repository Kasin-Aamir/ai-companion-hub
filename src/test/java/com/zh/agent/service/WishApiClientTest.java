package com.zh.agent.service;

import com.zh.agent.service.WishApiClient.ResultKind;
import com.zh.agent.service.WishApiClient.WishInput;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * WishApiClient 纯函数单测（铁律⑤）：输入解析 / 响应解析 / 限频与裁剪 / 回执文案 / 计数键。
 */
class WishApiClientTest {

    /* ===== parseInput ===== */

    @Test
    void parseInput_plainContent() {
        WishInput in = WishApiClient.parseInput("许愿 世界和平");
        assertEquals(null, in.nickname());
        assertEquals("世界和平", in.content());
    }

    @Test
    void parseInput_withNickname() {
        WishInput in = WishApiClient.parseInput("许愿 小明：想要一只猫");
        assertEquals("小明", in.nickname());
        assertEquals("想要一只猫", in.content());
        WishInput in2 = WishApiClient.parseInput("许愿 小明:想要一只猫"); // 半角冒号同义
        assertEquals("小明", in2.nickname());
    }

    @Test
    void parseInput_leadingChatDoesNotTrigger() {
        // 不是「许愿」开头 → null（普通聊天"我想许愿"不误伤）
        assertNull(WishApiClient.parseInput("今天想许愿考试顺利"));
        assertNull(WishApiClient.parseInput("许愿"));
        assertNull(WishApiClient.parseInput("许愿 "));
        assertNull(WishApiClient.parseInput(null));
    }

    @Test
    void parseInput_colonInContentMeansNicknamePrefix() {
        // 首个冒号前的短段视为昵称（约定行为，文档已写明）
        WishInput in = WishApiClient.parseInput("许愿 天下第一：武功高强");
        assertEquals("天下第一", in.nickname());
        assertEquals("武功高强", in.content());
    }

    /* ===== parseResult ===== */

    @Test
    void parseResult_successTrueIsOk() {
        WishApiClient client = new WishApiClient(null, null);
        assertEquals(ResultKind.OK, client.parseResult("{\"success\":true,\"id\":1}"));
        assertEquals(ResultKind.FAIL, client.parseResult("{\"success\":false,\"msg\":\"x\"}"));
        assertEquals(ResultKind.FAIL, client.parseResult("not json"));
        assertEquals(ResultKind.FAIL, client.parseResult(""));
    }

    /* ===== clampLimit / truncateContent / normalizeNickname / pickColor ===== */

    @Test
    void clampLimit_bounds() {
        assertEquals(1, WishApiClient.clampLimit(0));
        assertEquals(3, WishApiClient.clampLimit(3));
        assertEquals(10, WishApiClient.clampLimit(99));
    }

    @Test
    void truncateContent_capsAtMax() {
        assertEquals("短", WishApiClient.truncateContent("  短 "));
        String longText = "愿".repeat(120);
        String out = WishApiClient.truncateContent(longText);
        assertEquals(WishApiClient.CONTENT_MAX + 1, out.length());
        assertTrue(out.endsWith("…"));
    }

    @Test
    void normalizeNickname_fallsBackToQqTail() {
        assertEquals("QQ…0000", WishApiClient.normalizeNickname(null, 100000000L));
        assertEquals("QQ…0001", WishApiClient.normalizeNickname("  ", 1L));
        String longNick = "昵".repeat(20);
        assertEquals("昵".repeat(WishApiClient.NICKNAME_MAX), WishApiClient.normalizeNickname(longNick, 1L));
    }

    @Test
    void normalizeNickname_prefersQqNicknameUnlessExplicit() {
        assertEquals("阿屿", WishApiClient.normalizeNickname(null, "阿屿", 1L));
        assertEquals("阿屿", WishApiClient.normalizeNickname("  ", " 阿屿 ", 1L));
        assertEquals("昵称", WishApiClient.normalizeNickname("昵称", "阿屿", 1L));
        assertEquals("QQ…0001", WishApiClient.normalizeNickname(null, "Unknown", 1L));
    }

    @Test
    void pickColor_stableAndInPool() {
        for (String c : new String[]{"a", "b", "世界和平", "", null}) {
            assertTrue(java.util.Arrays.asList(WishApiClient.COLORS).contains(WishApiClient.pickColor(c)));
        }
        assertEquals(WishApiClient.pickColor("x"), WishApiClient.pickColor("x")); // 同内容颜色稳定
    }

    /* ===== countKey / renderReply / renderLimitReply ===== */

    @Test
    void countKey_containsUserAndDate() {
        String key = WishApiClient.countKey(100000000L, LocalDate.of(2026, 11, 7));
        assertTrue(key.startsWith("bot:state:blog:wish:100000000:"));
        assertTrue(key.endsWith("20261107"));
    }

    @Test
    void renderReply_containsWallLinkAndRemaining() {
        String text = WishApiClient.renderReply("https://example.com/v2/wish.html", "世界和平", 2);
        assertTrue(text.contains("许愿成功"));
        assertTrue(text.contains("https://example.com/v2/wish.html"));
        assertTrue(text.contains("还能许 2 个愿"));
    }

    @Test
    void renderReply_negativeRemainingClampsZero() {
        String text = WishApiClient.renderReply("https://x", "愿望", -1);
        assertTrue(text.contains("还能许 0 个愿"));
    }

    @Test
    void renderLimitReply_mentionsLimit() {
        assertTrue(WishApiClient.renderLimitReply(3).contains("每日 3 个"));
    }

    // ===== 光杆「许愿」格式提示（2026-11-07 B5 真机教训）=====

    @Test
    void isBareWish_bareWordTriggers() {
        assertTrue(WishApiClient.isBareWish("许愿"));
        assertTrue(WishApiClient.isBareWish("  许愿  "));
        assertTrue(WishApiClient.isBareWish("许愿！"));
        assertTrue(WishApiClient.isBareWish("许愿 ？"));
    }

    @Test
    void isBareWish_contentOrLeadingChatDoesNotTrigger() {
        // 带内容 / 前置聊天里的"想许愿" / null / 含"许愿"的其他词都不算光杆
        assertTrue(!WishApiClient.isBareWish("许愿 明天不掉头发"));
        assertTrue(!WishApiClient.isBareWish("许愿 昵称：明天不掉头发"));
        assertTrue(!WishApiClient.isBareWish("我想许愿"));
        assertTrue(!WishApiClient.isBareWish(null));
        assertTrue(!WishApiClient.isBareWish("许愿墙真好"));
    }

    @Test
    void renderHintReply_mentionsFormatAndLimit() {
        String text = WishApiClient.renderHintReply(3);
        assertTrue(text.contains("许愿 你的愿望"));
        assertTrue(text.contains("每日 3 个"));
        assertTrue(WishApiClient.renderHintReply(0).contains("每日 1 个")); // clamp 下限
    }
}
