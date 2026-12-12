package com.zh.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.LlmProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 联网搜索客户端。
 *
 * <p>按查询意图切换 topic，是为了让新闻类问题走 news 索引拿到时效结果，
 * 其余走通用索引，避免用错索引导致搜不到或返回过时内容。
 */
@Slf4j
@Service
public class TavilySearchClient {

    static final int MAX_SNIPPET_LEN = 200;

    private static final java.util.regex.Pattern NEWS_INTENT = java.util.regex.Pattern.compile(
            "新闻|热搜|头条|大事|资讯|发生了什么|最新消息");

    static String topicFor(String query) {
        return query != null && NEWS_INTENT.matcher(query).find() ? "news" : "general";
    }

    private final LlmProperties llm;
    // 超时压得比对话预算短：联网搜索是可选增强，卡住不能拖慢整轮回答。
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public TavilySearchClient(LlmProperties llm) {
        this.llm = llm;
    }

    public String searchBlock(String query) {
        String key = llm.getTavilyKey();
        // 没配 key 就当这项能力不存在，返回 null 让上层按「没搜到」继续，不要报错打断对话。
        if (key == null || key.isBlank()) return null;
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("query", query);
            body.put("max_results", 5);
            body.put("search_depth", "basic");
            String topic = topicFor(query);
            body.put("topic", topic);
            if ("news".equals(topic)) {
                // 新闻只要最近两天：更早的结果对「刚刚发生了什么」没意义，还会挤占上下文。
                body.put("days", 2);
            }

            Request request = new Request.Builder()
                    .url(llm.getTavilyApiUrl())
                    .addHeader("Authorization", "Bearer " + key.trim())
                    .post(RequestBody.create(mapper.writeValueAsString(body), MediaType.parse("application/json")))
                    .build();

            try (Response response = client.newCall(request).execute()) {
                String json = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    log.warn("Tavily HTTP {}: {}", response.code(), json);
                    return null;
                }
                return formatBlock(parseResults(json));
            }
        } catch (Exception e) {
            log.warn("Tavily 检索失败，降级: {}", e.getMessage());
            return null;
        }
    }

    static List<String[]> parseResults(String json) throws Exception {
        Map<?, ?> map = new ObjectMapper().readValue(json, Map.class);
        List<String[]> out = new ArrayList<>();
        Object results = map.get("results");
        if (results instanceof List<?> list) {
            for (Object o : list) {
                if (o instanceof Map<?, ?> r) {
                    out.add(new String[]{
                            r.get("title") == null ? "" : String.valueOf(r.get("title")),
                            r.get("content") == null ? "" : String.valueOf(r.get("content"))
                    });
                }
            }
        }
        return out;
    }

    static String formatBlock(List<String[]> results) {
        if (results == null || results.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("\n【实时联网检索结果】以下是刚刚从网上搜到的资料，供回答时参考；与问题无关的部分可以无视：\n");
        int i = 1;
        for (String[] r : results) {
            String snippet = r[1];
            // 单条截到 200 字：五条全量塞进去会把历史对话挤出上下文，反而答不好当前问题。
            if (snippet.length() > MAX_SNIPPET_LEN) snippet = snippet.substring(0, MAX_SNIPPET_LEN) + "…";
            sb.append(i++).append(". ").append(r[0]).append("：").append(snippet).append('\n');
        }
        return sb.toString();
    }
}
