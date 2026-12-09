package com.zh.agent.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** token 流水记录的纯函数：usage 字段容错 + user 消息摘要（不含 DB/异步） */
class TokenUsageRecorderTest {

    @Test
    void usageIntHandlesNumbersStringsAndMissing() {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("prompt_tokens", 1200);
        u.put("completion_tokens", "88");
        u.put("total_tokens", -5);
        assertEquals(1200, TokenUsageRecorder.usageInt(u, "prompt_tokens"));
        assertEquals(88, TokenUsageRecorder.usageInt(u, "completion_tokens"));
        assertEquals(0, TokenUsageRecorder.usageInt(u, "total_tokens"));   // 负数夹到 0
        assertEquals(0, TokenUsageRecorder.usageInt(u, "missing"));
        assertEquals(0, TokenUsageRecorder.usageInt(null, "prompt_tokens"));
    }

    @Test
    void usageDetailReadsReasoningAndCached() {
        Map<String, Object> u = new LinkedHashMap<>();
        Map<String, Object> ctd = new LinkedHashMap<>();
        ctd.put("reasoning_tokens", 71);
        Map<String, Object> ptd = new LinkedHashMap<>();
        ptd.put("cached_tokens", 2176);
        u.put("completion_tokens_details", ctd);
        u.put("prompt_tokens_details", ptd);
        assertEquals(71, TokenUsageRecorder.usageDetail(u, "completion_tokens_details", "reasoning_tokens"));
        assertEquals(2176, TokenUsageRecorder.usageDetail(u, "prompt_tokens_details", "cached_tokens"));
    }

    @Test
    void usageDetailToleratesMissingDetails() {
        Map<String, Object> u = new LinkedHashMap<>();
        u.put("prompt_tokens", 100);
        assertEquals(0, TokenUsageRecorder.usageDetail(u, "completion_tokens_details", "reasoning_tokens"));
        assertEquals(0, TokenUsageRecorder.usageDetail(null, "prompt_tokens_details", "cached_tokens"));
        // details 存在但字段缺失
        u.put("completion_tokens_details", new LinkedHashMap<String, Object>());
        assertEquals(0, TokenUsageRecorder.usageDetail(u, "completion_tokens_details", "reasoning_tokens"));
    }

    @Test
    void previewTakesLastUserMessage() {
        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", "人设"));
        messages.add(Map.of("role", "user", "content", "第一句"));
        messages.add(Map.of("role", "assistant", "content", "回复"));
        messages.add(Map.of("role", "user", "content", "最后一句"));
        assertEquals("最后一句", TokenUsageRecorder.preview(messages));
    }

    @Test
    void previewHandlesMultimodalAndTruncates() {
        Map<String, Object> imgPart = Map.of("type", "image_url", "image_url", "base64...");
        Map<String, Object> textPart = Map.of("type", "text", "text", "这是什么");
        List<Object> content = List.of(textPart, imgPart);
        List<Map<String, Object>> messages = List.of(Map.of("role", "user", "content", content));
        String p = TokenUsageRecorder.preview(messages);
        assertTrue(p.contains("这是什么"));
        assertTrue(p.contains("[image_url]"));

        String longText = "x".repeat(200);
        assertEquals(81, TokenUsageRecorder.preview(List.of(Map.of("role", "user", "content", longText))).length());
    }

    @Test
    void previewEmptyOnNull() {
        assertEquals("", TokenUsageRecorder.preview(null));
        assertEquals("", TokenUsageRecorder.preview(List.of()));
    }
}
