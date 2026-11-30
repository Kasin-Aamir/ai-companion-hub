package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlogCommentService 纯逻辑单测（昵称/内容/目标/IP/分页清洗，铁律⑤；纯函数不起容器） */
class BlogCommentServiceTest {

    /* ==================== sanitizeNickname ==================== */

    @Test
    @DisplayName("昵称：空白/null 兜「路过的访客」，压内部空白，超长截断补 …")
    void nicknameSanitized() {
        assertEquals(BlogCommentService.NICKNAME_ANONYMOUS, BlogCommentService.sanitizeNickname(null));
        assertEquals(BlogCommentService.NICKNAME_ANONYMOUS, BlogCommentService.sanitizeNickname("   "));
        assertEquals("阿 屿", BlogCommentService.sanitizeNickname(" 阿   屿 "));
        String cut = BlogCommentService.sanitizeNickname("名".repeat(50) + "超出部分");
        assertEquals(BlogCommentService.NICKNAME_MAX + 1, cut.length());
        assertEquals("名".repeat(40) + "…", cut);
        assertEquals("游客甲", BlogCommentService.sanitizeNickname("游客甲"));
    }

    /* ==================== sanitizeContent ==================== */

    @Test
    @DisplayName("内容：空白/超 300 字不合法返回 null，合法项压空白")
    void contentSanitized() {
        assertNull(BlogCommentService.sanitizeContent(null));
        assertNull(BlogCommentService.sanitizeContent("   "));
        assertNull(BlogCommentService.sanitizeContent("留".repeat(301)));
        assertEquals("好 文 章", BlogCommentService.sanitizeContent("  好\n文   章 "));
        assertNotNull(BlogCommentService.sanitizeContent("留".repeat(300)));
    }

    /* ==================== sanitizeTarget ==================== */

    @Test
    @DisplayName("目标：null/空 → 留言板；合法 slug 归一小写；非法形态（大写/中文/符号/超长）拒绝")
    void targetSanitized() {
        assertEquals(BlogCommentService.TARGET_BOARD, BlogCommentService.sanitizeTarget(null));
        assertEquals(BlogCommentService.TARGET_BOARD, BlogCommentService.sanitizeTarget("  "));
        assertEquals("pitfall-logs-2026", BlogCommentService.sanitizeTarget("Pitfall-Logs-2026"));
        assertNull(BlogCommentService.sanitizeTarget("页面上乱写的' OR 1=1--"));
        assertNull(BlogCommentService.sanitizeTarget("中文标题"));
        assertNull(BlogCommentService.sanitizeTarget("a_b"));
        assertNull(BlogCommentService.sanitizeTarget("a".repeat(65)));
        assertNotNull(BlogCommentService.sanitizeTarget("a".repeat(64)));
    }

    /* ==================== sanitizePage ==================== */

    @Test
    @DisplayName("分页：page 下限 1，size clamp 1~100")
    void pageSanitized() {
        assertEquals(1, BlogCommentService.sanitizePage(0, 10)[0]);
        assertEquals(1, BlogCommentService.sanitizePage(-5, 0)[1]);
        assertEquals(BlogCommentService.PAGE_SIZE_MAX, BlogCommentService.sanitizePage(1, 999)[1]);
        assertEquals(7, BlogCommentService.sanitizePage(7, 20)[0]);
        assertEquals(20, BlogCommentService.sanitizePage(1, 20)[1]);
    }

    /* ==================== resolveIp ==================== */

    @Test
    @DisplayName("IP：XFF 首段优先，多段取第一个，全空兜 unknown")
    void resolveIpCases() {
        assertEquals("1.2.3.4", BlogCommentService.resolveIp("1.2.3.4, 10.0.0.1", "10.0.0.9"));
        assertEquals("1.2.3.4", BlogCommentService.resolveIp("1.2.3.4", null));
        assertEquals("10.0.0.9", BlogCommentService.resolveIp(null, "10.0.0.9"));
        assertEquals("unknown", BlogCommentService.resolveIp(null, null));
        assertEquals("unknown", BlogCommentService.resolveIp(" , ", ""));
    }

    /* ==================== containsLink（禁外链防线） ==================== */

    @Test
    @DisplayName("外链：协议头/www./常见域名形态全拦，普通中文与单词不打误伤")
    void linkDetection() {
        assertTrue(BlogCommentService.containsLink("看我主页 https://spam.example.com/x"));
        assertTrue(BlogCommentService.containsLink("去 www.taobao.com 看看"));
        assertTrue(BlogCommentService.containsLink("访问 evil.xyz 试试"));
        assertTrue(BlogCommentService.containsLink("加了夫人的夫人的站点 xy.TOP "));
        assertTrue(BlogCommentService.containsLink("http://x.cn"));
        assertFalse(BlogCommentService.containsLink("这篇文章写得真好，学习了"));
        assertFalse(BlogCommentService.containsLink("我用 Java 写了个机器人"));
        assertFalse(BlogCommentService.containsLink("python.footbar 不是域名（无顶级后缀）"));
        assertFalse(BlogCommentService.containsLink(""));
        assertFalse(BlogCommentService.containsLink(null));
    }
}
