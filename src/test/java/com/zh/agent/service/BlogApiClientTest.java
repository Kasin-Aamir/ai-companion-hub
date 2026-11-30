package com.zh.agent.service;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlogApiClient 纯函数单测（铁律⑤）：posts 解析 / 渲染拼装 / 条数与站点归一。
 */
class BlogApiClientTest {

    /* ===== parsePosts ===== */

    @Test
    void parsePosts_normalList() throws Exception {
        String json = """
                {"success":true,"total":2,"page":1,"size":5,"posts":[
                  {"slug":"hello-world","title":"第一篇","summary":"摘要","viewCount":12,"publishedAt":"2026-11-06"},
                  {"slug":"b","title":"第二篇"}
                ]}""";
        List<BlogApiClient.PostBrief> out = BlogApiClient.parsePosts(json);
        assertEquals(2, out.size());
        assertEquals("hello-world", out.get(0).slug());
        assertEquals("第一篇", out.get(0).title());
        assertEquals(12, out.get(0).viewCount());
        assertEquals("2026-11-06", out.get(0).publishedAt());
        assertNull(out.get(1).viewCount()); // 缺 viewCount 容错为 null
        assertEquals("", out.get(1).publishedAt());
    }

    @Test
    void parsePosts_successFalseReturnsNull() throws Exception {
        assertNull(BlogApiClient.parsePosts("{\"success\":false,\"msg\":\"博客暂不可用\"}"));
    }

    @Test
    void parsePosts_missingPostsOrNull() throws Exception {
        assertNull(BlogApiClient.parsePosts("{\"success\":true}"));
        assertNull(BlogApiClient.parsePosts("{\"success\":true,\"posts\":null}"));
    }

    @Test
    void parsePosts_viewCountAsStringTolerated() throws Exception {
        // Jackson 数字也可能被上游序列化成字符串，容错为 null 不炸
        List<BlogApiClient.PostBrief> out =
                BlogApiClient.parsePosts("{\"success\":true,\"posts\":[{\"slug\":\"s\",\"title\":\"t\",\"viewCount\":\"7\"}]}");
        assertEquals(1, out.size());
        assertNull(out.get(0).viewCount());
    }

    /* ===== render ===== */

    @Test
    void render_listsTitleViewDateAndLink() {
        List<BlogApiClient.PostBrief> posts = List.of(
                new BlogApiClient.PostBrief("你好世界", "hello-world", 42, "2026-11-06"),
                new BlogApiClient.PostBrief("没有浏览量的", "b", null, ""));
        String text = BlogApiClient.render("https://example.com/", posts);
        assertTrue(text.startsWith("📖 幽幽的博客 · 最新 2 篇："));
        assertTrue(text.contains("1. 你好世界（👁 42） 2026-11-06"));
        assertTrue(text.contains("https://example.com/post.html?slug=hello-world"));
        assertTrue(text.contains("2. 没有浏览量的（👁 0）")); // viewCount null 兜 0，无日期不追加空尾巴
        assertTrue(text.contains("/post.html?slug=b"));
    }

    @Test
    void render_blankSiteFallsBackToDomain() {
        String text = BlogApiClient.render("", List.of(new BlogApiClient.PostBrief("t", "s", 1, "")));
        assertTrue(text.contains("https://example.com/post.html?slug=s"));
    }

    @Test
    void render_titleTruncatedWithEllipsis() {
        String longTitle = "标".repeat(40);
        String text = BlogApiClient.render("https://x.cn",
                List.of(new BlogApiClient.PostBrief(longTitle, "s", 0, "")));
        assertTrue(text.contains("标".repeat(30) + "…"));
    }

    /* ===== clampCount / normalizeSite ===== */

    @Test
    void clampCount_bounds() {
        assertEquals(1, BlogApiClient.clampCount(0));
        assertEquals(1, BlogApiClient.clampCount(-5));
        assertEquals(5, BlogApiClient.clampCount(5));
        assertEquals(10, BlogApiClient.clampCount(99));
    }

    @Test
    void normalizeSite_trimsTrailingSlash() {
        assertEquals("https://example.com", BlogApiClient.normalizeSite("https://example.com/"));
        assertEquals("https://example.com", BlogApiClient.normalizeSite("  https://example.com  "));
        assertEquals("https://example.com", BlogApiClient.normalizeSite(null));
    }
}
