package com.zh.agent.component;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 日记文本清洗单测（2026-11-16）：
 * 修“手滑发日记”时把 [voice]/[daily]、`|`、标题前缀原样暴露给主人的问题。
 */
class DiaryTextTest {

    @Test
    void stripsTagsAndTurnsPipesIntoSentenceBreaks() {
        String raw = "喂，主人 | 日记我写好了，别偷看啊 | 周四那笔账你还记着没 [voice] [daily]";
        assertEquals("喂，主人，日记我写好了，别偷看啊，周四那笔账你还记着没", DiaryText.clean(raw));
    }

    @Test
    void removesDiaryTitlePrefix() {
        String raw = "日记——\n凌晨三点，他还在敲键盘。";
        assertEquals("凌晨三点，他还在敲键盘。", DiaryText.clean(raw));
    }

    @Test
    void keepsOrdinaryDiaryProse() {
        String raw = "今天主人终于按时吃饭了，我没夸他，但记住了。";
        assertEquals(raw, DiaryText.clean(raw));
    }

    @Test
    void truncatesVeryLongDiary() {
        String raw = "啊".repeat(400);
        String cleaned = DiaryText.clean(raw);
        assertTrue(cleaned.length() <= 301, "应截断到 300 字以内");
        assertTrue(cleaned.endsWith("…"));
    }

    @Test
    void blankInputBecomesEmpty() {
        assertEquals("", DiaryText.clean(null));
        assertEquals("", DiaryText.clean("   "));
    }
}
