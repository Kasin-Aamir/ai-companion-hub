package com.zh.agent.component;

import com.zh.entity.ChatLog;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * FlashbackPicker 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class FlashbackPickerTest {

    private static ChatLog log(String role, String content, LocalDateTime time) {
        ChatLog l = new ChatLog();
        l.setUserId(1L);
        l.setRole(role);
        l.setContent(content);
        l.setCreateTime(time);
        return l;
    }

    @Test
    void interestingFiltersCommandsAndUrls() {
        FlashbackPicker.Params p = FlashbackPicker.DEFAULT_PARAMS;
        assertFalse(FlashbackPicker.isInteresting(null, p));
        assertFalse(FlashbackPicker.isInteresting("", p));
        assertFalse(FlashbackPicker.isInteresting("好", p));
        assertFalse(FlashbackPicker.isInteresting("!帮助", p));
        assertFalse(FlashbackPicker.isInteresting("/start", p));
        assertFalse(FlashbackPicker.isInteresting("看这个 https://a.b/c", p));
        assertFalse(FlashbackPicker.isInteresting("[CQ:image,file=x.jpg]", p));
        assertFalse(FlashbackPicker.isInteresting("提醒我明天起床", p));
        assertFalse(FlashbackPicker.isInteresting("今日运势", p));
        assertFalse(FlashbackPicker.isInteresting("😀😀😀", p));
        assertFalse(FlashbackPicker.isInteresting("。。。。。", p));
        assertFalse(FlashbackPicker.isInteresting("[系统触发]主动消息", p));
        assertTrue(FlashbackPicker.isInteresting("今天加班到十点，好累啊", p));
        assertTrue(FlashbackPicker.isInteresting("那我先去洗澡了喵", p));
    }

    @Test
    void sanitizeClampsBadConfig() {
        FlashbackPicker.Params p = FlashbackPicker.sanitize(0, 9999, null);
        assertEquals(1, p.minLength());
        assertEquals(500, p.maxLength());
        assertEquals(3, p.maxPick());

        FlashbackPicker.Params p2 = FlashbackPicker.sanitize(50, 10, 0);
        assertEquals(50, p2.minLength());
        assertEquals(50, p2.maxLength());
        assertEquals(1, p2.maxPick());
    }

    @Test
    void pickFiltersDedupesAndRespectsMaxPick() {
        List<ChatLog> logs = new ArrayList<>();
        List<Integer> days = new ArrayList<>();
        LocalDateTime t = LocalDateTime.of(2026, 10, 7, 12, 0);
        logs.add(log("user", "今天加班到十点，好累啊", t));
        logs.add(log("user", "今天加班到十点，好累啊", t));
        logs.add(log("user", "帮我看看这个 https://x.com", t));
        logs.add(log("user", "嗯", t));
        logs.add(log("assistant", "辛苦啦，抱抱，早点休息喵～", t));
        logs.add(log("user", "周末想去爬山，你陪我嘛", t));
        days.addAll(List.of(30, 30, 30, 30, 30, 30));
        FlashbackPicker.Params p = new FlashbackPicker.Params(4, 120, 2);

        List<FlashbackPicker.Picked> picked = FlashbackPicker.pick(logs, days, p, 42L);
        assertEquals(2, picked.size());

        assertTrue(picked.stream().allMatch(x -> !x.content().contains("http")));
        assertTrue(picked.stream().noneMatch(x -> x.content().equals("嗯")));
    }

    @Test
    void pickRotatesAcrossDayBuckets() {
        List<ChatLog> logs = new ArrayList<>();
        List<Integer> days = new ArrayList<>();
        LocalDateTime t = LocalDateTime.of(2026, 10, 7, 12, 0);

        logs.add(log("user", "一天前的消息内容比较长一点", t)); days.add(1);
        logs.add(log("user", "十天前的消息内容也比较长哦", t)); days.add(10);
        logs.add(log("user", "三十天前的内容同样很长呀", t)); days.add(30);
        logs.add(log("assistant", "三十天前 bot 的垫底回复也很长喵", t)); days.add(30);
        FlashbackPicker.Params p = new FlashbackPicker.Params(4, 120, 3);

        List<FlashbackPicker.Picked> picked = FlashbackPicker.pick(logs, days, p, 7L);
        assertEquals(3, picked.size());

        assertEquals(Set.of(1, 10, 30), picked.stream().map(FlashbackPicker.Picked::daysAgo)
                .collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void pickIsStableForSameSeedAndDiffersAcrossUsers() {
        List<ChatLog> logs = new ArrayList<>();
        List<Integer> days = new ArrayList<>();
        LocalDateTime t = LocalDateTime.of(2026, 10, 7, 12, 0);
        for (int i = 0; i < 20; i++) {
            logs.add(log("user", "第" + i + "条有点长度的候选消息内容" + i, t));
            days.add(30);
        }
        FlashbackPicker.Params p = new FlashbackPicker.Params(4, 120, 5);
        List<String> a = FlashbackPicker.pick(logs, days, p, 100L).stream().map(FlashbackPicker.Picked::content).toList();
        List<String> b = FlashbackPicker.pick(logs, days, p, 100L).stream().map(FlashbackPicker.Picked::content).toList();
        assertEquals(a, b);
        List<String> c = FlashbackPicker.pick(logs, days, p, 999L).stream().map(FlashbackPicker.Picked::content).toList();
        assertNotEquals(a, c);
    }

    @Test
    void pickHandlesNullAndMismatchedInput() {
        assertTrue(FlashbackPicker.pick(null, null, FlashbackPicker.DEFAULT_PARAMS, 1L).isEmpty());
        List<ChatLog> logs = List.of(log("user", "一条够长的消息内容呀", LocalDateTime.now()));
        assertTrue(FlashbackPicker.pick(logs, List.of(), FlashbackPicker.DEFAULT_PARAMS, 1L).isEmpty());
        assertTrue(FlashbackPicker.pick(logs, List.of(30), null, 1L).isEmpty());
    }

    @Test
    void nearestActiveDayFallsBackToNextDayWithData() {
        java.time.LocalDate today = java.time.LocalDate.of(2026, 11, 6);
        java.util.Map<java.time.LocalDate, Long> counts = new java.util.HashMap<>();
        counts.put(today.minusDays(9), 50L);

        assertEquals(today.minusDays(9),
                FlashbackPicker.nearestActiveDay(counts, today, 7, 7));

        assertNull(FlashbackPicker.nearestActiveDay(counts, today, 3, 3));
    }

    @Test
    void nearestActiveDayPrefersCloserDay() {
        java.time.LocalDate today = java.time.LocalDate.of(2026, 11, 6);
        java.util.Map<java.time.LocalDate, Long> counts = new java.util.HashMap<>();
        counts.put(today.minusDays(7), 10L);
        counts.put(today.minusDays(11), 99L);
        assertEquals(today.minusDays(7),
                FlashbackPicker.nearestActiveDay(counts, today, 7, 7));
    }

    @Test
    void nearestActiveDayHandlesEmptyAndZeroCounts() {
        java.time.LocalDate today = java.time.LocalDate.of(2026, 11, 6);
        assertNull(FlashbackPicker.nearestActiveDay(null, today, 7, 7));
        assertNull(FlashbackPicker.nearestActiveDay(java.util.Map.of(), today, 7, 7));

        java.util.Map<java.time.LocalDate, Long> zeros = new java.util.HashMap<>();
        zeros.put(today.minusDays(7), 0L);
        assertNull(FlashbackPicker.nearestActiveDay(zeros, today, 7, 7));
    }

    @Test
    void stripsTrailingEmotionTagOnly() {
        assertEquals("再发本小姐就往你代码里埋bug",
                FlashbackPicker.stripEmotionTag("再发本小姐就往你代码里埋bug [angry]"));
        assertEquals("正常句子[引用]保留", FlashbackPicker.stripEmotionTag("正常句子[引用]保留"));
        assertEquals("", FlashbackPicker.stripEmotionTag(null));
        assertEquals("纯标签 [happy] 你好", FlashbackPicker.stripEmotionTag("纯标签 [happy] 你好"));
    }

    @Test
    void renderReturnsNullWhenEmpty() {
        assertNull(FlashbackPicker.render(List.of()));
        assertNull(FlashbackPicker.render(null));
    }

    @Test
    void renderTrimsLongContentAndShowsDaysAgo() {
        String longText = "很".repeat(100);
        List<FlashbackPicker.Picked> picked = List.of(
                new FlashbackPicker.Picked(longText, LocalDateTime.now(), 365));
        String s = FlashbackPicker.render(picked);
        assertNotNull(s);
        assertTrue(s.contains("365 天前"));
        assertTrue(s.contains("…"));
        assertFalse(s.contains("很".repeat(100)));
    }
}
