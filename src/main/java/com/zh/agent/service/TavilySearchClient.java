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
 * Tavily 联网检索客户端（免费档 1000 次/月）。
 * 路线：SearchIntentGate 命中 → 这里检索 → 结果注入 system prompt → 正常生成；
 * key 未配置 / 调用失败 / 无结果 都返回 null，调用方自动降级（铁律②）。
 */
@Slf4j
@Service
public class TavilySearchClient {

    /** 单条摘要注入 prompt 的最大长度（控 token） */
    static final int MAX_SNIPPET_LEN = 200;

    /** 新闻类意图词：命中则走 Tavily news 专档——general 档搜"今天有什么新闻"这类大水词
     *  会混进大量无关过期页（2026-11-11 实测：general 返回英文安全资讯页，news 档返回带
     *  发布时间的当日中文新闻），模型拿到垃圾资料只能含糊其辞 */
    private static final java.util.regex.Pattern NEWS_INTENT = java.util.regex.Pattern.compile(
            "新闻|热搜|头条|大事|资讯|发生了什么|最新消息");

    /** 查询 → Tavily topic 档位（纯函数，单测覆盖） */
    static String topicFor(String query) {
        return query != null && NEWS_INTENT.matcher(query).find() ? "news" : "general";
    }

    private final LlmProperties zhipu;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build();
    private final ObjectMapper mapper = new ObjectMapper();

    public TavilySearchClient(LlmProperties zhipu) {
        this.zhipu = zhipu;
    }

    /**
     * 检索并格式化为 prompt 注入块。
     * @return 注入文本；key 未配/失败/无结果返回 null（调用方降级）
     */
    public String searchBlock(String query) {
        String key = zhipu.getTavilyKey();
        if (key == null || key.isBlank()) return null;
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("query", query);
            body.put("max_results", 5);
            body.put("search_depth", "basic");
            String topic = topicFor(query);
            body.put("topic", topic);
            if ("news".equals(topic)) {
                body.put("days", 2); // 只要最近 48h 的新闻，过期资讯不如不给
            }

            Request request = new Request.Builder()
                    .url(zhipu.getTavilyApiUrl())
                    .addHeader("Authorization", "Bearer " + key.trim())
                    .post(RequestBody.create(mapper.writeValueAsString(body), MediaType.parse("application/json")))
                    .build();

            try (Response response = client.newCall(request).execute()) {
                String json = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    log.warn("🔍 Tavily HTTP {}: {}", response.code(), json);
                    return null;
                }
                return formatBlock(parseResults(json));
            }
        } catch (Exception e) {
            log.warn("🔍 Tavily 检索失败，降级: {}", e.getMessage());
            return null;
        }
    }

    /** 解析 Tavily 响应 → [标题, 摘要] 列表（纯函数，单测覆盖） */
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

    /** 结果列表 → prompt 注入块；空结果返回 null（纯函数，单测覆盖） */
    static String formatBlock(List<String[]> results) {
        if (results == null || results.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("\n【实时联网检索结果】以下是刚刚从网上搜到的资料，供回答时参考；与问题无关的部分可以无视：\n");
        int i = 1;
        for (String[] r : results) {
            String snippet = r[1];
            if (snippet.length() > MAX_SNIPPET_LEN) snippet = snippet.substring(0, MAX_SNIPPET_LEN) + "…";
            sb.append(i++).append(". ").append(r[0]).append("：").append(snippet).append('\n');
        }
        return sb.toString();
    }
}
