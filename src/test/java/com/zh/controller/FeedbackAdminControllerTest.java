package com.zh.controller;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** FeedbackAdminController 纯函数单测：标题/正文/降级链接的构造规则 */
class FeedbackAdminControllerTest {

    @Test
    @DisplayName("类型白名单：非法值回落 other")
    void cleanCategory() {
        assertEquals("bug", FeedbackAdminController.cleanCategory("bug"));
        assertEquals("suggestion", FeedbackAdminController.cleanCategory("suggestion"));
        assertEquals("other", FeedbackAdminController.cleanCategory(""));
        assertEquals("other", FeedbackAdminController.cleanCategory("null"));
        assertEquals("other", FeedbackAdminController.cleanCategory("hack"));
    }

    @Test
    @DisplayName("标题构造：前缀 + 原文；过长截断")
    void buildIssueTitle() {
        assertEquals("[反馈·Bug] 语音发送失败",
                FeedbackAdminController.buildIssueTitle("bug", "语音发送失败"));
        assertEquals("[反馈·建议] 加个导出",
                FeedbackAdminController.buildIssueTitle("suggestion", " 加个导出 "));
        assertEquals("", FeedbackAdminController.buildIssueTitle("bug", "   "));
        String longTitle = "很".repeat(200);
        String out = FeedbackAdminController.buildIssueTitle("bug", longTitle);
        assertTrue(out.length() <= FeedbackAdminController.MAX_TITLE_LEN);
        assertTrue(out.endsWith("…"));
    }

    @Test
    @DisplayName("正文构造：内容段 + 环境段（可关）+ 固定脚注")
    void buildIssueBody() {
        String withEnv = FeedbackAdminController.buildIssueBody("bug", "复现步骤……",
                "- Java: 17", "2026-12-10T12:00");
        assertTrue(withEnv.startsWith("## 反馈内容"));
        assertTrue(withEnv.contains("复现步骤……"));
        assertTrue(withEnv.contains("## 环境"));
        assertTrue(withEnv.contains("- Java: 17"));
        assertTrue(withEnv.contains("SECURITY.md"));

        String noEnv = FeedbackAdminController.buildIssueBody("bug", "正文", "", "2026-12-10T12:00");
        assertFalse(noEnv.contains("## 环境"));
        assertTrue(noEnv.contains("来源：bot 后台反馈入口"));
    }

    @Test
    @DisplayName("环境块：只含 Java/OS/运行时长，不含路径占位")
    void envBlock() {
        String env = FeedbackAdminController.envBlock("17.0.9", "Linux", "amd64", 3 * 3600_000L + 5 * 60_000L);
        assertTrue(env.contains("- Java: 17.0.9"));
        assertTrue(env.contains("- OS: Linux amd64"));
        assertTrue(env.contains("3 小时 5 分"));
        assertFalse(env.contains("password"));
    }

    @Test
    @DisplayName("降级链接：指向目标仓 new issue 且带预填 title/body")
    void fallbackUrl() {
        String url = FeedbackAdminController.fallbackUrl(
                FeedbackAdminController.DEFAULT_REPO,
                "[反馈·Bug] 语音发送失败",
                "## 反馈内容\n\n正文");
        assertTrue(url.startsWith("https://github.com/" + FeedbackAdminController.DEFAULT_REPO + "/issues/new?title="));
        assertTrue(url.contains("body="));
        // 中文与空格必须被编码，不允许裸字符破坏 URL
        assertFalse(url.contains("语音发送失败"));
    }
}
