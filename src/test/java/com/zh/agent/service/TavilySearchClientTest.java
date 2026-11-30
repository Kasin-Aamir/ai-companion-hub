package com.zh.agent.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** TavilySearchClient 解析/格式化纯函数单测（铁律③） */
class TavilySearchClientTest {

    @Test
    @DisplayName("标准 Tavily 响应解析出 [标题,摘要] 列表")
    void parseResults() throws Exception {
        String json = """
                {"query":"北京天气","results":[
                  {"title":"北京天气预报","content":"今天多云，23℃","url":"https://a.com/1"},
                  {"title":"空气质量","content":"良","url":"https://a.com/2"}
                ]}
                """;
        List<String[]> out = TavilySearchClient.parseResults(json);
        assertEquals(2, out.size());
        assertEquals("北京天气预报", out.get(0)[0]);
        assertEquals("今天多云，23℃", out.get(0)[1]);
    }

    @Test
    @DisplayName("results 缺失/为空 → 空列表")
    void parseEmpty() throws Exception {
        assertTrue(TavilySearchClient.parseResults("{\"results\":[]}").isEmpty());
        assertTrue(TavilySearchClient.parseResults("{}").isEmpty());
    }

    @Test
    @DisplayName("空结果 formatBlock 返回 null（触发调用方降级）")
    void formatEmptyNull() {
        assertNull(TavilySearchClient.formatBlock(null));
        assertNull(TavilySearchClient.formatBlock(List.of()));
    }

    @Test
    @DisplayName("正常结果格式化为带序号的注入块")
    void formatBlock() {
        String block = TavilySearchClient.formatBlock(List.of(
                new String[]{"标题A", "内容A"},
                new String[]{"标题B", "内容B"}));
        assertTrue(block.startsWith("\n【实时联网检索结果】"));
        assertTrue(block.contains("1. 标题A：内容A"));
        assertTrue(block.contains("2. 标题B：内容B"));
    }

    @Test
    @DisplayName("超长摘要截断到 200 字符加省略号")
    void longSnippetTruncated() {
        String longContent = "字".repeat(500);
        String block = TavilySearchClient.formatBlock(java.util.Collections.singletonList(new String[]{"t", longContent}));
        assertTrue(block.contains("…" + System.lineSeparator()) || block.contains("…"));
        // 截断后总长度应远小于原文
        assertTrue(block.length() < 400);
    }

    @Test
    @DisplayName("新闻类查询路由到 topic=news，其余走 general")
    void topicFor() {
        assertEquals("news", TavilySearchClient.topicFor("今天有什么新闻"));
        assertEquals("news", TavilySearchClient.topicFor("微博热搜第一是谁"));
        assertEquals("news", TavilySearchClient.topicFor("最近有什么大事"));
        assertEquals("news", TavilySearchClient.topicFor("AI 圈有什么最新消息"));
        // 天气/比分/汇率等时效类但非新闻类的仍走 general
        assertEquals("general", TavilySearchClient.topicFor("明天上海天气怎么样"));
        assertEquals("general", TavilySearchClient.topicFor("英镑汇率多少"));
        assertEquals("general", TavilySearchClient.topicFor("今天几号"));
        // 边界
        assertEquals("general", TavilySearchClient.topicFor(null));
        assertEquals("general", TavilySearchClient.topicFor(""));
        // 防误触：寒暄里的"最近"不带新闻词不路由
        assertEquals("general", TavilySearchClient.topicFor("你最近怎么样呀"));
    }
}
