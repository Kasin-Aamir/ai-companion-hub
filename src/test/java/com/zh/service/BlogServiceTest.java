package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlogService 纯逻辑单测（摘要提取/标签解析/slug 校验生成，铁律⑤；纯函数不起容器） */
class BlogServiceTest {

    /* ==================== extractSummary ==================== */

    @Test
    @DisplayName("摘要提取：去代码块/图片/标题/引用/列表符，压空白，保留行内代码与链接文字")
    void summaryStripsMarkdown() {
        String md = "# 标题\n\n```java\nint x = 1;\n```\n\n![图](https://x/a.png)\n\n"
                + "正文有 `inline` 代码和[链接文字](https://x)。\n\n> 引用一句\n\n- 列表项\n1. 有序项";
        String s = BlogService.extractSummary(md, 200);
        assertFalse(s.contains("int x"));
        assertFalse(s.contains("!["));
        assertFalse(s.contains("https://x/a.png"));
        assertFalse(s.contains("#"));
        assertFalse(s.contains(">"));
        assertTrue(s.contains("inline"));
        assertTrue(s.contains("链接文字"));
        assertTrue(s.contains("列表项"));
        assertTrue(s.contains("有序项"));
    }

    @Test
    @DisplayName("摘要提取：超长截断补省略号，空/null 安全")
    void summaryTruncateAndBlank() {
        String longMd = "字".repeat(500);
        String s = BlogService.extractSummary(longMd, 120);
        assertEquals(121, s.length());
        assertTrue(s.endsWith("…"));
        assertEquals("", BlogService.extractSummary(null, 120));
        assertEquals("", BlogService.extractSummary("   \n\t ", 120));
    }

    /* ==================== parseTags ==================== */

    @Test
    @DisplayName("标签解析：中英文逗号/顿号/分号均可分隔，去空去重，保序")
    void tagsParse() {
        List<String> tags = BlogService.parseTags("Java, 踩坑、Redis；MySQL；java ,, 前端");
        assertEquals(List.of("Java", "踩坑", "Redis", "MySQL", "java", "前端"), tags);
    }

    @Test
    @DisplayName("标签解析：限 8 个、剔超长项、null/空白返回空列表")
    void tagsLimits() {
        assertEquals(8, BlogService.parseTags("a,b,c,d,e,f,g,h,i,j").size());
        assertEquals(List.of("ok"), BlogService.parseTags("ok,this-tag-is-way-too-long-for-limit"));
        assertEquals(List.of(), BlogService.parseTags(null));
        assertEquals(List.of(), BlogService.parseTags(" , ,"));
    }

    /* ==================== isValidSlug ==================== */

    @Test
    @DisplayName("slug 校验：仅小写字母/数字/连字符，不以连字符开头结尾，1~128 位")
    void slugValidate() {
        assertTrue(BlogService.isValidSlug("a"));
        assertTrue(BlogService.isValidSlug("20261106-qqbot-arch"));
        assertTrue(BlogService.isValidSlug("post-1-2-3"));
        assertFalse(BlogService.isValidSlug("-abc"));
        assertFalse(BlogService.isValidSlug("abc-"));
        assertFalse(BlogService.isValidSlug("Abc"));
        assertFalse(BlogService.isValidSlug("有中文"));
        assertFalse(BlogService.isValidSlug("a b"));
        assertFalse(BlogService.isValidSlug(""));
        assertFalse(BlogService.isValidSlug(null));
        assertFalse(BlogService.isValidSlug("a".repeat(129)));
        assertTrue(BlogService.isValidSlug("a".repeat(128)));
    }

    /* ==================== generateSlug ==================== */

    @Test
    @DisplayName("slug 生成：ASCII 保留连字，中文/空标题回退 post-时间-随机")
    void slugGenerate() {
        assertEquals("hello-world-2", BlogService.generateSlug("Hello, World! 2"));
        assertEquals("spring-boot-101", BlogService.generateSlug("  Spring BOOT 101 "));
        String fallback = BlogService.generateSlug("赛博女仆诞生记");
        assertTrue(BlogService.isValidSlug(fallback), "中文标题回退 slug 也必须合法: " + fallback);
        assertTrue(fallback.startsWith("post-"));
        assertTrue(BlogService.isValidSlug(BlogService.generateSlug(null)));
        assertTrue(BlogService.isValidSlug(BlogService.generateSlug("!!!")));
    }

    /* ==================== sanitizeCategory ==================== */

    @Test
    @DisplayName("分类清洗：空白回退未分类，超长截断 50")
    void categorySanitize() {
        assertEquals("技术", BlogService.sanitizeCategory(" 技术 "));
        assertEquals("未分类", BlogService.sanitizeCategory("   "));
        assertEquals("未分类", BlogService.sanitizeCategory(null));
        assertEquals(50, BlogService.sanitizeCategory("类".repeat(60)).length());
    }

    /* ==================== escapeLike（关键词搜索，2026-11-06） ==================== */

    @Test
    @DisplayName("LIKE 转义：通配符与反斜杠前置 \\\\，普通字符原样")
    void likeEscape() {
        assertEquals("100\\%", BlogService.escapeLike("100%"));
        assertEquals("a\\_b", BlogService.escapeLike("a_b"));
        assertEquals("a\\\\b", BlogService.escapeLike("a\\b"));
        assertEquals("赛博女仆", BlogService.escapeLike(" 赛博女仆 ").trim());
        assertEquals("", BlogService.escapeLike(null));
        assertEquals("java", BlogService.escapeLike("java"));
    }
}
