package com.zh.task;

import com.zh.agent.service.BlogApiClient.PostBrief;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlogFeedService 纯函数单测（铁律⑤）：目标解析 / 判新 / 已见集合合并 / 文案 / 间隔与到点。
 */
class BlogFeedServiceTest {

    private static PostBrief post(String slug, String title, Integer views) {
        return new PostBrief(title, slug, views, "2026-11-07");
    }

    /* ===== parseTargets ===== */

    @Test
    void parseTargets_normalMixed() {
        List<BlogFeedService.FeedTarget> out = BlogFeedService.parseTargets("group:123,friend:456");
        assertEquals(2, out.size());
        assertEquals(new BlogFeedService.FeedTarget("group", 123), out.get(0));
        assertEquals(new BlogFeedService.FeedTarget("friend", 456), out.get(1));
    }

    @Test
    void parseTargets_toleratesSeparatorsAndFullWidthColon() {
        List<BlogFeedService.FeedTarget> out = BlogFeedService.parseTargets("GROUP:100；friend：200");
        assertEquals(2, out.size());
        assertEquals("group", out.get(0).type());
        assertEquals(200, out.get(1).id());
        // 只有空白没有冒号的片段不解析（格式要求 type:id）
        assertEquals(1, BlogFeedService.parseTargets("friend 300,group:1").size());
    }

    @Test
    void parseTargets_illegalPiecesIgnored() {
        assertEquals(List.of(), BlogFeedService.parseTargets("group:abc,unknown:5,group:,friend:-1,垃圾"));
        assertEquals(List.of(), BlogFeedService.parseTargets(null));
        assertEquals(List.of(), BlogFeedService.parseTargets("  "));
    }

    /* ===== selectNew ===== */

    @Test
    void selectNew_noBaselineReturnsEmpty() {
        List<PostBrief> fetched = List.of(post("a", "新文", 0));
        assertTrue(BlogFeedService.selectNew(fetched, Set.of(), false).isEmpty());
    }

    @Test
    void selectNew_findsUnseenSlugs() {
        List<PostBrief> fetched = List.of(post("c", "最新", 1), post("b", "次新", 2), post("a", "旧文", 3));
        List<PostBrief> out = BlogFeedService.selectNew(fetched, Set.of("a", "b"), true);
        assertEquals(1, out.size());
        assertEquals("c", out.get(0).slug());
    }

    @Test
    void selectNew_capsAtAnnounceMax() {
        List<PostBrief> fetched = List.of(
                post("e", "5", 0), post("d", "4", 0), post("c", "3", 0), post("b", "2", 0), post("a", "1", 0));
        List<PostBrief> out = BlogFeedService.selectNew(fetched, Set.of(), true);
        assertEquals(BlogFeedService.ANNOUNCE_MAX, out.size());
        assertEquals("e", out.get(0).slug()); // API 序 = 最新在前
    }

    @Test
    void selectNew_skipsBlankSlug() {
        List<PostBrief> fetched = List.of(post("", "无 slug", 0), post("b", "正常", 0));
        List<PostBrief> out = BlogFeedService.selectNew(fetched, Set.of(), true);
        assertEquals(1, out.size());
        assertEquals("b", out.get(0).slug());
    }

    /* ===== mergeSeen ===== */

    @Test
    void mergeSeen_unionsNewFirstAndDedups() {
        List<PostBrief> fetched = List.of(post("c", "", 0), post("b", "", 0));
        String out = BlogFeedService.mergeSeen(fetched, Set.of("a", "b"));
        assertEquals("c,b,a", out);
    }

    @Test
    void mergeSeen_capsAtLimitDroppingOldest() {
        List<PostBrief> fetched = List.of(post("z", "", 0));
        Set<String> old = new java.util.LinkedHashSet<>();
        for (int i = 0; i < BlogFeedService.SEEN_CAP; i++) old.add("s" + i);
        String out = BlogFeedService.mergeSeen(fetched, old);
        String[] parts = out.split(",");
        assertEquals(BlogFeedService.SEEN_CAP, parts.length);
        assertEquals("z", parts[0]);
        assertFalse(out.contains("s" + (BlogFeedService.SEEN_CAP - 1))); // 尾部最旧被挤掉
    }

    @Test
    void mergeSeen_emptyInputGivesEmptyString() {
        assertEquals("", BlogFeedService.mergeSeen(List.of(), Set.of()));
    }

    /* ===== renderAnnouncement ===== */

    @Test
    void renderAnnouncement_containsTitleLinkAndViews() {
        String text = BlogFeedService.renderAnnouncement("https://example.com/",
                post("hello-world", "你好世界", 42));
        assertTrue(text.startsWith("📝 幽幽的博客更新啦！"));
        assertTrue(text.contains("《你好世界》"));
        assertTrue(text.contains("https://example.com/post.html?slug=hello-world"));
        assertTrue(text.contains("👁 42"));
    }

    @Test
    void renderAnnouncement_blankTitleAndNoViews() {
        String text = BlogFeedService.renderAnnouncement("", post("s", "  ", null));
        assertTrue(text.contains("《（无题）》"));
        assertTrue(text.contains("https://example.com/post.html?slug=s")); // 站点空落默认域名
        assertFalse(text.contains("👁"));
    }

    /* ===== clampInterval / dueForPoll ===== */

    @Test
    void clampInterval_bounds() {
        assertEquals(15, BlogFeedService.clampInterval(0));
        assertEquals(15, BlogFeedService.clampInterval(1));
        assertEquals(30, BlogFeedService.clampInterval(30));
        assertEquals(1440, BlogFeedService.clampInterval(9999));
    }

    @Test
    void dueForPoll_nullMeansDue() {
        assertTrue(BlogFeedService.dueForPoll(null, System.currentTimeMillis(), 15));
    }

    @Test
    void dueForPoll_intervalBoundary() {
        long now = 1_000_000L;
        assertFalse(BlogFeedService.dueForPoll(now - 14 * 60_000L, now, 15));
        assertTrue(BlogFeedService.dueForPoll(now - 15 * 60_000L, now, 15));
    }
}
