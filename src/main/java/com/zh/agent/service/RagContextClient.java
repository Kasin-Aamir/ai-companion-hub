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

/**
 * RAG 检索上下文客户端（知识库）。
 * <p>
 * 部署期开关（默认关闭）：关闭时行为与旧版完全一致；开启后检索失败必须静默回落普通对话，
 * 不允许因为 RAG 不可用而让机器人失联（功能降级死命令）。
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
    private final OkHttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public RagContextClient(@Value("${rag.enabled:false}") boolean enabled,
                            @Value("${rag.base-url:http://127.0.0.1:8100}") String baseUrl,
                            @Value("${rag.token:}") String token,
                            @Value("${rag.timeout-ms:1500}") long timeoutMs,
                            @Value("${rag.top-k:5}") int topK,
                            @Value("${rag.max-chars:1500}") int maxChars) {
        this.enabled = enabled;
        this.baseUrl = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        this.token = token == null ? "" : token;
        this.topK = Math.max(1, Math.min(topK, 20));
        this.maxChars = Math.max(200, Math.min(maxChars, 4000));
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

    /**
     * @return 可直接注入 system 的上下文；不可用/无命中/异常时返回 null（调用方回落普通对话）
     */
    public String contextBlock(long userId, String query) {
        if (!enabled || baseUrl.isEmpty() || query == null || query.isBlank()) {
            return null;
        }
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("query", query);
            body.put("top_k", topK);
            body.put("max_chars", maxChars);
            body.put("session_id", "qqbot");
            // 私聊传真实用户；群聊由调用方传 0（公共租户），避免私聊记忆进群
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
                    log.warn("RAG 检索失败，回落普通对话: http={}", response.code());
                    return null;
                }
                JsonNode node = mapper.readTree(response.body().bytes());
                String context = node.path("context").asText("");
                return context.isBlank() ? null : context;
            }
        } catch (Exception e) {
            log.warn("RAG 检索异常，回落普通对话: {}", e.getMessage());
            return null;
        }
    }
}
