package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SearchIntentGate 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class SearchIntentGateTest {

    @Test
    @DisplayName("显式搜索指令命中")
    void explicitSearch() {
        assertTrue(SearchIntentGate.shouldSearch("帮我查一下明天天气"));
        assertTrue(SearchIntentGate.shouldSearch("百度一下周杰伦新专辑"));
        assertTrue(SearchIntentGate.shouldSearch("搜一下最近的新闻"));
        assertTrue(SearchIntentGate.shouldSearch("查查今天股市怎么样"));
    }

    @Test
    @DisplayName("时效敏感内容命中")
    void timeSensitive() {
        assertTrue(SearchIntentGate.shouldSearch("今天天气怎么样"));
        assertTrue(SearchIntentGate.shouldSearch("国庆节放假安排出来了吗"));
        assertTrue(SearchIntentGate.shouldSearch("昨晚比赛比分多少"));
        assertTrue(SearchIntentGate.shouldSearch("美元汇率现在多少"));
        assertTrue(SearchIntentGate.shouldSearch("那个电影票房怎么样了"));
        assertTrue(SearchIntentGate.shouldSearch("最新一集更新了吗"));
        assertTrue(SearchIntentGate.shouldSearch("最近有什么好看的电影"));
        assertTrue(SearchIntentGate.shouldSearch("今天几号了"));
    }

    @Test
    @DisplayName("普通闲聊不触发")
    void casualChatNoSearch() {
        assertFalse(SearchIntentGate.shouldSearch("你今天过得怎么样呀"));
        assertFalse(SearchIntentGate.shouldSearch("最近怎么样？好久不见"));
        assertFalse(SearchIntentGate.shouldSearch("你好呀"));
        assertFalse(SearchIntentGate.shouldSearch("抱抱我"));
        assertFalse(SearchIntentGate.shouldSearch("给我讲个笑话"));
        assertFalse(SearchIntentGate.shouldSearch("陪我聊聊天"));
    }

    @Test
    @DisplayName("空值安全")
    void nullSafe() {
        assertFalse(SearchIntentGate.shouldSearch(null));
        assertFalse(SearchIntentGate.shouldSearch(""));
        assertFalse(SearchIntentGate.shouldSearch("   "));
    }
}
