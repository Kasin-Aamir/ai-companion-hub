package com.zh.task;

import com.zh.agent.service.BlogApiClient.WishBrief;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BlogWishFeedService 纯函数单测（铁律⑤，B7）：按 id 判新 / 已见最大 id / 播报文案。
 * 目标解析 parseTargets / 间隔 clampInterval / 到点 dueForPoll 复用 B1，已在 BlogFeedServiceTest 覆盖。
 */
class BlogWishFeedServiceTest {

    private static WishBrief wish(long id, String nickname, String content) {
        return new WishBrief(id, nickname, content, "2026-11-07", 0);
    }

    /* ===== selectNew（按 id 判新） ===== */

    @Test
    void selectNew_noBaselineReturnsEmpty() {
        List<WishBrief> fetched = List.of(wish(5, "小明", "世界和平"));
        assertTrue(BlogWishFeedService.selectNew(fetched, 0L, false).isEmpty());
    }

    @Test
    void selectNew_onlyIdsGreaterThanSeen() {
        List<WishBrief> fetched = List.of(wish(9, "a", "x"), wish(7, "b", "y"), wish(5, "c", "z"));
        List<WishBrief> out = BlogWishFeedService.selectNew(fetched, 7L, true);
        assertEquals(1, out.size());
        assertEquals(9, out.get(0).id());
    }

    @Test
    void selectNew_cappedAtAnnounceMax() {
        List<WishBrief> fetched = List.of(
                wish(14, "a", "1"), wish(13, "b", "2"), wish(12, "c", "3"),
                wish(11, "d", "4"), wish(10, "e", "5"));
        List<WishBrief> out = BlogWishFeedService.selectNew(fetched, 9L, true);
        assertEquals(BlogWishFeedService.ANNOUNCE_MAX, out.size());
        assertEquals(14, out.get(0).id());
        assertEquals(12, out.get(BlogWishFeedService.ANNOUNCE_MAX - 1).id());
    }

    @Test
    void selectNew_allSeenReturnsEmpty() {
        List<WishBrief> fetched = List.of(wish(3, "a", "x"), wish(2, "b", "y"));
        assertTrue(BlogWishFeedService.selectNew(fetched, 3L, true).isEmpty());
    }

    /* ===== maxWishId ===== */

    @Test
    void maxWishId_emptyKeepsOld() {
        assertEquals(42L, BlogWishFeedService.maxWishId(List.of(), 42L));
    }

    @Test
    void maxWishId_takesMaxEvenIfUnordered() {
        assertEquals(15L, BlogWishFeedService.maxWishId(
                List.of(wish(8, "a", "x"), wish(15, "b", "y"), wish(3, "c", "z")), 5L));
    }

    @Test
    void maxWishId_oldMaxWinsIfLarger() {
        assertEquals(100L, BlogWishFeedService.maxWishId(List.of(wish(7, "a", "x")), 100L));
    }

    /* ===== renderAnnouncement ===== */

    @Test
    void renderAnnouncement_normal() {
        String text = BlogWishFeedService.renderAnnouncement("https://example.com/",
                wish(6, "小明", "希望考试全过"));
        assertTrue(text.contains("希望考试全过"));
        assertTrue(text.contains("小明"));
        assertTrue(text.endsWith("https://example.com/v2/wish.html"));
    }

    @Test
    void renderAnnouncement_blankNicknameAndContentFallback() {
        String text = BlogWishFeedService.renderAnnouncement("https://example.com",
                wish(6, "  ", ""));
        assertTrue(text.contains("一位路过的旅人"));
        assertTrue(text.contains("（愿望内容为空）"));
    }

    /* ===== Redis 键约定 ===== */

    @Test
    void seenKeyHasBotStatePrefix() {
        // 部署前清 bot:state:* 必须能一并清掉（overview 部署纪律）
        assertTrue(BlogWishFeedService.SEEN_KEY.startsWith("bot:state:"));
    }
}
