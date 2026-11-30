package com.zh.task;

import com.zh.agent.service.BlogApiClient.PostBrief;
import com.zh.agent.service.BlogApiClient.WishBrief;
import com.zh.task.BlogWeeklyService;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** B9 幽幽周报纯函数单测（铁律⑤） */
class BlogWeeklyServiceTest {

    // ===== parseCron =====

    @Test
    void parseCron_validAndInvalid() {
        assertEquals(LocalTime.of(21, 0), BlogWeeklyService.parseCron("21:00"));
        assertEquals(LocalTime.of(9, 5), BlogWeeklyService.parseCron(" 09:05 "));
        assertNull(BlogWeeklyService.parseCron(null));
        assertNull(BlogWeeklyService.parseCron(""));
        assertNull(BlogWeeklyService.parseCron("25:00"));
        assertNull(BlogWeeklyService.parseCron("垃圾"));
    }

    // ===== parseDate =====

    @Test
    void parseDate_datetimeAndPlainDate() {
        assertEquals(LocalDate.of(2026, 11, 3), BlogWeeklyService.parseDate("2026-11-03 12:00:00"));
        assertEquals(LocalDate.of(2026, 11, 3), BlogWeeklyService.parseDate("2026-11-03"));
        assertNull(BlogWeeklyService.parseDate(null));
        assertNull(BlogWeeklyService.parseDate(""));
        assertNull(BlogWeeklyService.parseDate("not-a-date"));
    }

    // ===== countRecent* =====

    @Test
    void countRecentPosts_countsWithinWindow() {
        LocalDate since = LocalDate.of(2026, 11, 1);
        List<PostBrief> posts = List.of(
                new PostBrief("a", "a", 1, "2026-11-03 12:00:00"), // 窗口内
                new PostBrief("b", "b", 2, "2026-10-20 08:00:00"), // 窗口外
                new PostBrief("c", "c", 3, "2026-11-01 00:00:00"), // 窗口边界（since 当天算）
                new PostBrief("d", "d", 4, "垃圾时间"));            // 解析失败不计
        assertEquals(2, BlogWeeklyService.countRecentPosts(posts, since));
    }

    @Test
    void countRecentWishes_countsWithinWindow() {
        LocalDate since = LocalDate.of(2026, 11, 1);
        List<WishBrief> wishes = List.of(
                new WishBrief(1, "n", "w1", "2026-11-05 10:00:00", 0),
                new WishBrief(2, "n", "w2", "2026-10-01 10:00:00", 0),
                new WishBrief(3, "n", "w3", "bad", 0));
        assertEquals(1, BlogWeeklyService.countRecentWishes(wishes, since));
    }

    // ===== totalViews / topBlessedWish =====

    @Test
    void totalViews_sumsIgnoringNull() {
        List<PostBrief> posts = List.of(
                new PostBrief("a", "a", 5, "2026-11-01"),
                new PostBrief("b", "b", null, "2026-11-02"),
                new PostBrief("c", "c", 7, "2026-11-03"));
        assertEquals(12, BlogWeeklyService.totalViews(posts));
        assertEquals(0, BlogWeeklyService.totalViews(List.of()));
    }

    @Test
    void topBlessedWish_picksMaxPositiveOrNull() {
        List<WishBrief> wishes = List.of(
                new WishBrief(1, "n", "low", "2026-11-01", 2),
                new WishBrief(2, "n", "top", "2026-11-02", 9),
                new WishBrief(3, "n", "zero", "2026-11-03", 0));
        assertEquals("top", BlogWeeklyService.topBlessedWish(wishes).content());
        assertEquals(9, BlogWeeklyService.topBlessedWish(wishes).blessCount());
        assertNull(BlogWeeklyService.topBlessedWish(List.of(
                new WishBrief(4, "n", "zero", "2026-11-01", 0))));
        assertNull(BlogWeeklyService.topBlessedWish(List.of()));
    }

    // ===== renderViewSection =====

    @Test
    void renderViewSection_firstRunAndDelta() {
        assertTrue(BlogWeeklyService.renderViewSection(100, -1).contains("暂无增量基线"));
        assertTrue(BlogWeeklyService.renderViewSection(100, 60).contains("本周 +40"));
        // 快照异常大于当前值时 clamp 到 +0（不显负数）
        assertTrue(BlogWeeklyService.renderViewSection(50, 60).contains("本周 +0"));
    }

    // ===== renderWeekly =====

    @Test
    void renderWeekly_fullText() {
        String text = BlogWeeklyService.renderWeekly(
                LocalDate.of(2026, 11, 1), 2, 100, 60, 3,
                new WishBrief(1, "旅人", "希望头发卡自己回来", "2026-11-02", 9));
        assertTrue(text.contains("11月1日"));
        assertTrue(text.contains("新文章 2 篇"));
        assertTrue(text.contains("累计阅读 100"));
        assertTrue(text.contains("本周 +40"));
        assertTrue(text.contains("新愿望 3 条"));
        assertTrue(text.contains("「希望头发卡自己回来」×9"));
    }

    @Test
    void renderWeekly_noTopWishOmitsSection() {
        String text = BlogWeeklyService.renderWeekly(LocalDate.of(2026, 11, 1), 0, 0, -1, 0, null);
        assertTrue(text.contains("新文章 0 篇"));
        assertTrue(text.contains("暂无增量基线"));
        assertTrue(!text.contains("最受欢迎的愿望"));
    }
}
