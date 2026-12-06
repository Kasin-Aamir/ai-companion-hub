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
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.Map;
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
    private static final String CONFIG_FILE = "bot-config.json";

    private final AtomicInteger failureStreak = new AtomicInteger();
    private volatile long skipUntilMs = 0L;
    private volatile long timeoutMs = 2500;
    private final OkHttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    public RagContextClient() {
        this.http = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    private Map<String, String> loadRagConfig() {
        Map<String, String> cfg = new java.util.HashMap<>();
        try {
            File file = new File(CONFIG_FILE);
            if (file.exists()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> raw = mapper.readValue(file, Map.class);
                for (Map.Entry<String, Object> e : raw.entrySet()) {
                    if (e.getKey() != null && e.getValue() != null) {
                        cfg.put(e.getKey().toLowerCase(), String.valueOf(e.getValue()));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("读取 bot-config.json 失败，用默认 RAG 配置: {}", e.getMessage());
        }
        return cfg;
    }

    private static String ragKey(Map<String, String> cfg, String key, String def) {
        String v = cfg.get(key);
        if (v == null || v.isBlank()) return def;
        return v.trim();
    }

    public boolean isEnabled() {
        Map<String, String> cfg = loadRagConfig();
        return "true".equalsIgnoreCase(ragKey(cfg, "ragenabled", "false"));
    }

    public String contextBlock(long userId, String query) {
        Map<String, String> cfg = loadRagConfig();
        String enabled = ragKey(cfg, "ragenabled", "false");
        if (!"true".equalsIgnoreCase(enabled)) {
            return null;
        }
        String baseUrl = ragKey(cfg, "ragbaseurl", "http://127.0.0.1:8100");
        if (baseUrl.isEmpty()) {
            return null;
        }
        baseUrl = baseUrl.replaceAll("/+$", "");
        String token = ragKey(cfg, "ragtoken", "");
        String query_ = (query == null) ? "" : query;
        if (query_.isBlank()) {
            return null;
        }

        long timeout = parseLong(ragKey(cfg, "ragtimeoutms", "2500"), 2500);
        timeout = Math.max(200, Math.min(timeout, 10000));
        OkHttpClient client = http;
        if (timeout != timeoutMs) {
            timeoutMs = timeout;
            client = new OkHttpClient.Builder()
                    .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .writeTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                    .build();
            log.info("RAG 超时热更: {}ms", timeoutMs);
        }

        int topK = (int) parseLong(ragKey(cfg, "ragtopk", "5"), 5);
        topK = Math.max(1, Math.min(topK, 20));
        int maxChars = (int) parseLong(ragKey(cfg, "ragmaxchars", "1500"), 1500);
        maxChars = Math.max(200, Math.min(maxChars, 4000));
        int circuitFailures = (int) parseLong(ragKey(cfg, "ragcircuitfailures", "3"), 3);
        circuitFailures = Math.max(1, circuitFailures);
        long circuitCooldownMs = parseLong(ragKey(cfg, "ragcircuitcooldownms", "60000"), 60000);
        circuitCooldownMs = Math.max(1000, circuitCooldownMs);

        String rerank = ragKey(cfg, "ragrerank", "default");
        if (!rerank.matches("(?i)(on|off|default)")) rerank = "default";
        String recallMode = ragKey(cfg, "ragrecallmode", "both");
        if (!recallMode.matches("(?i)(both|vector|fts)")) recallMode = "both";

        if (System.currentTimeMillis() < skipUntilMs) {
            return null;
        }
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("query", query_);
            body.put("top_k", topK);
            body.put("max_chars", maxChars);
            body.put("session_id", "qqbot");
            body.put("rerank", rerank);
            body.put("recall_mode", recallMode);
            if (userId > 0) {
                body.put("user_id", String.valueOf(userId));
            }
            Request.Builder builder = new Request.Builder()
                    .url(baseUrl + "/api/v1/retrieval/context")
                    .post(RequestBody.create(mapper.writeValueAsBytes(body), JSON));
            if (!token.isEmpty()) {
                builder.header("X-RAG-Token", token);
            }
            try (Response response = client.newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    recordFailure(circuitFailures, circuitCooldownMs, "http=" + response.code());
                    return null;
                }
                JsonNode node = mapper.readTree(response.body().bytes());
                String context = node.path("context").asText("");
                recordSuccess();
                return context.isBlank() ? null : context;
            }
        } catch (Exception e) {
            recordFailure(circuitFailures, circuitCooldownMs, e.getMessage());
            return null;
        }
    }

    private void recordSuccess() {
        failureStreak.set(0);
        skipUntilMs = 0L;
    }

    private void recordFailure(int circuitFailures, long circuitCooldownMs, String reason) {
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

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
