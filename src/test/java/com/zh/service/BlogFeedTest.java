package com.zh.service;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlogFeed 纯函数单测（铁律⑤）：转义 / RFC-822 / RSS 与 sitemap 拼装 / base 归一。
 */
class BlogFeedTest {

    private Map<String, Object> post(String slug, String title, String summary, String date) {
        Map<String, Object> m = new HashMap<>();
        m.put("slug", slug);
        m.put("title", title);
        m.put("summary", summary);
        m.put("category", "技术");
        m.put("publishedAt", date);
        return m;
    }

    /* ===== escapeXml ===== */

    @Test
    void escapeXml_coversAllFive() {
        assertEquals("&amp;&lt;&gt;&quot;&apos;", BlogFeed.escapeXml("&<>\"'"));
    }

    @Test
    void escapeXml_noDoubleEscape() {
        assertEquals("a&amp;b", BlogFeed.escapeXml("a&b"));
    }

    @Test
    void escapeXml_nullAndEmpty() {
        assertEquals("", BlogFeed.escapeXml(null));
        assertEquals("", BlogFeed.escapeXml(""));
    }

    /* ===== toRfc822 ===== */

    @Test
    void toRfc822_isoDateToRfc822() {
        // 2026-11-05 是周四
        assertEquals("Thu, 05 Nov 2026 00:00:00 +0800", BlogFeed.toRfc822("2026-11-05"));
    }

    @Test
    void toRfc822_acceptsLongerIsoAndNull() {
        assertEquals("Thu, 05 Nov 2026 00:00:00 +0800", BlogFeed.toRfc822("2026-11-05T12:30:00"));
        assertNull(BlogFeed.toRfc822(null));
        assertNull(BlogFeed.toRfc822("  "));
        assertNull(BlogFeed.toRfc822("不是日期"));
    }

    /* ===== buildRss ===== */

    @Test
    void buildRss_containsItemsAndEscapes() {
        String rss = BlogFeed.buildRss("https://example.com/",
                List.of(post("hello-world", "标题<b>&x", "摘要", "2026-11-05")));
        assertTrue(rss.startsWith("<?xml"));
        assertTrue(rss.contains("<rss version=\"2.0\">"));
        assertTrue(rss.contains("<title>标题&lt;b&gt;&amp;x</title>"));
        assertTrue(rss.contains("https://example.com/post.html?slug=hello-world"));
        assertTrue(rss.contains("<pubDate>Thu, 05 Nov 2026 00:00:00 +0800</pubDate>"));
        assertTrue(rss.contains("<category>技术</category>"));
    }

    @Test
    void buildRss_nullSlugSkipped_emptyListStillValid() {
        Map<String, Object> bad = post(null, "t", "s", null);
        String rss = BlogFeed.buildRss("https://example.com", List.of(bad));
        assertFalse(rss.contains("<item>"));
        assertTrue(rss.contains("</channel>"));

        String empty = BlogFeed.buildRss(null, null);
        assertTrue(empty.contains("https://example.com/")); // base 兜底默认域名
        assertFalse(empty.contains("<item>"));
    }

    /* ===== buildSitemap ===== */

    @Test
    void buildSitemap_staticPagesPlusPosts() {
        String xml = BlogFeed.buildSitemap("https://example.com",
                List.of(post("a", "t", "s", "2026-11-05")));
        assertTrue(xml.contains("<loc>https://example.com/</loc>"));
        assertTrue(xml.contains("<loc>https://example.com/blog.html</loc>"));
        assertTrue(xml.contains("<loc>https://example.com/about.html</loc>"));
        assertTrue(xml.contains("<loc>https://example.com/post.html?slug=a</loc>"));
        assertTrue(xml.contains("<lastmod>2026-11-05</lastmod>"));
    }

    /** T28：v2 新版全套静态页必须进 sitemap（管理台 editor 与 404 除外，文章规范 URL 仍走旧版 post.html） */
    @Test
    void buildSitemap_coversV2Pages() {
        String xml = BlogFeed.buildSitemap("https://example.com", List.of());
        for (String p : new String[]{
                "/v2/", "/v2/blog.html", "/v2/games.html", "/v2/wish.html",
                "/v2/youyou.html", "/v2/now.html", "/v2/archives.html", "/v2/friends.html",
                "/v2/about.html", "/v2/post.html", "/v2/log.html", "/v2/tools.html", "/v2/board.html",
                "/archives.html", "/friends.html"}) {
            assertTrue(xml.contains("<loc>https://example.com" + p + "</loc>"), "缺少 " + p);
        }
        // editor/404 不收录；已下线的 music.html 不再出现；文章详情不出现 v2 变体（防重复内容）
        assertFalse(xml.contains("editor.html"));
        assertFalse(xml.contains("404.html"));
        assertFalse(xml.contains("music.html"));
        assertFalse(xml.contains("/v2/post.html?slug="));
    }

    @Test
    void buildSitemap_missingDateOmitsLastmod() {
        String xml = BlogFeed.buildSitemap("https://example.com", List.of(post("b", "t", "s", null)));
        assertTrue(xml.contains("post.html?slug=b</loc></url>"));
    }

    /* ===== lastmodOf / normalizeBase ===== */

    @Test
    void lastmodOf_edgeCases() {
        assertNull(BlogFeed.lastmodOf(Map.of()));
        assertEquals("2026-01-02", BlogFeed.lastmodOf(Map.of("publishedAt", "2026-01-02T10:00:00")));
        assertNull(BlogFeed.lastmodOf(Map.of("publishedAt", "bad")));
    }

    @Test
    void normalizeBase_trimsTrailingSlash_andDefaults() {
        assertEquals("https://x.cn", BlogFeed.normalizeBase("https://x.cn/"));
        assertEquals("https://x.cn", BlogFeed.normalizeBase("https://x.cn"));
        assertEquals("https://example.com", BlogFeed.normalizeBase(null));
        assertEquals("https://example.com", BlogFeed.normalizeBase("  "));
    }
}
