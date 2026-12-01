package com.zh.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 知识库检索的客户端与熔断器。
 *
 * <p>连续失败达到阈值后短路一段时间，避免检索服务异常时每条消息都等满超时；
 * 熔断期间直接返回空上下文，让对话退化为纯模型回答而不是被拖慢。
 */
@Component
public class RagContextClient {

    private static final Logger log = LoggerFactory.getLogger(RagContextClient.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private final boolean enabled;
    private final String baseUrl;
    private final String token;
    private final int topK;
    private final int maxChars;
    private final int circuitFailures;
    private final long circuitCooldownMs;
    private final AtomicInteger failureStreak = new AtomicInteger();
    private volatile long skipUntilMs = 0L;
    private final OkHttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public RagContextClient(@Value("${rag.enabled:false}") boolean enabled,
                            @Value("${rag.base-url:http://127.0.0.1:8100}") String baseUrl,
                            @Value("${rag.token:}") String token,
                            @Value("${rag.timeout-ms:1500}") long timeoutMs,
                            @Value("${rag.top-k:5}") int topK,
                            @Value("${rag.max-chars:1500}") int maxChars,
                            @Value("${rag.circuit-failures:3}") int circuitFailures,
                            @Value("${rag.circuit-cooldown-ms:60000}") long circuitCooldownMs) {
        this.enabled = enabled;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.token = token == null ? "" : token;
        this.topK = Math.max(1, Math.min(topK, 20));
        this.maxChars = Math.max(200, Math.min(maxChars, 4000));
        this.circuitFailures = Math.max(1, circuitFailures);
        this.circuitCooldownMs = Math.max(1000, circuitCooldownMs);
        long safeTimeout = Math.max(200, Math.min(timeoutMs, 10000));
        this.http = new OkHttpClient.Builder()
                .connectTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .readTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .writeTimeout(safeTimeout, TimeUnit.MILLISECONDS)
                .build();
    }

    public boolean isEnabled() {
        return enabled;
    }

    public String contextBlock(long userId, String query) {
        if (!enabled || baseUrl.isEmpty() || query == null || query.isBlank()) {
            return null;
        }
        if (System.currentTimeMillis() < skipUntilMs) {
            return null;
        }
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("query", query);
            body.put("top_k", topK);
            body.put("max_chars", maxChars);
            body.put("session_id", "qqbot");

            if (userId > 0) {
                body.put("user_id", String.valueOf(userId));
            }
            Request.Builder builder = new Request.Builder()
                    .url(baseUrl + "/api/v1/retrieval/context")
                    .post(RequestBody.create(mapper.writeValueAsBytes(body), JSON));
            if (!token.isEmpty()) {
                builder.header("X-RAG-Token", token);
            }
            try (Response response = http.newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    recordFailure("http=" + response.code());
                    return null;
                }
                JsonNode node = mapper.readTree(response.body().bytes());
                String context = node.path("context").asText("");
                recordSuccess();
                return context.isBlank() ? null : context;
            }
        } catch (Exception e) {
            recordFailure(e.getMessage());
            return null;
        }
    }

    private void recordSuccess() {
        failureStreak.set(0);
        skipUntilMs = 0L;
    }

    private void recordFailure(String reason) {
        int streak = failureStreak.incrementAndGet();
        if (streak >= circuitFailures) {
            skipUntilMs = System.currentTimeMillis() + circuitCooldownMs;
            failureStreak.set(0);
            log.warn("RAG 连续失败 {} 次，熔断 {}s，期间直接回落普通对话: {}",
                    streak, circuitCooldownMs / 1000, reason);
        } else {
            log.warn("RAG 检索失败，回落普通对话 ({}/{}): {}", streak, circuitFailures, reason);
        }
    }
}
