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
import java.util.HashMap;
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

    private static final String TOKEN_ENV = "RAG_TOKEN";

    private final AtomicInteger failureStreak = new AtomicInteger();
    private volatile long skipUntilMs = 0L;
    private volatile long timeoutMs = 2500;
    private final OkHttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    private final boolean runtime;

    private final boolean tEnabled;
    private final String tBase;
    private final String tToken;
    private final long tTimeout;
    private final int tTopK;
    private final int tMaxChars;
    private final int tCircuitFailures;
    private final long tCircuitCooldown;

    private record RagSettings(boolean enabled, String baseUrl, String token, long timeoutMs,
                               int topK, int maxChars, int circuitFailures, long circuitCooldownMs,
                               String rerank, String recallMode) {}

    public RagContextClient() {
        this.runtime = true;
        this.tEnabled = false;
        this.tBase = "";
        this.tToken = "";
        this.tTimeout = 2500;
        this.tTopK = 5;
        this.tMaxChars = 1500;
        this.tCircuitFailures = 3;
        this.tCircuitCooldown = 60_000;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    RagContextClient(boolean enabled, String baseUrl, String token, long timeoutMs,
                     int topK, int maxChars, int circuitFailures, long circuitCooldownMs) {
        this.runtime = false;
        this.tEnabled = enabled;
        this.tBase = baseUrl;
        this.tToken = token;
        this.tTimeout = timeoutMs;
        this.tTopK = topK;
        this.tMaxChars = maxChars;
        this.tCircuitFailures = circuitFailures;
        this.tCircuitCooldown = circuitCooldownMs;
        this.http = new OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build();
    }

    private Map<String, String> loadRagConfig() {
        Map<String, String> cfg = new HashMap<>();
        try {
            File file = new File(CONFIG_FILE);
            if (file.exists()) {
                @SuppressWarnings("unchecked")
                Map<String, Object> raw = mapper.readValue(file, Map.class);
                for (Map.Entry<String, Object> e : raw.entrySet()) {
                    // 键统一转小写：同一份配置里大小写写法不一，读的时候归一化比要求用户改配置省事。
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
        if (!runtime) return tEnabled;
        Map<String, String> cfg = loadRagConfig();
        return "true".equalsIgnoreCase(ragKey(cfg, "ragenabled", "false"));
    }

    public String contextBlock(long userId, String query) {
        RagSettings s = runtime ? resolveRuntime() : new RagSettings(
                tEnabled, tBase, tToken, tTimeout, tTopK, tMaxChars,
                tCircuitFailures, tCircuitCooldown, "default", "both");
        return execute(s, userId, query);
    }

    private RagSettings resolveRuntime() {
        Map<String, String> cfg = loadRagConfig();
        boolean enabled = "true".equalsIgnoreCase(ragKey(cfg, "ragenabled", "false"));
        String baseUrl = ragKey(cfg, "ragbaseurl", "http://127.0.0.1:8100");
        long timeout = clamp(parseLong(ragKey(cfg, "ragtimeoutms", "2500"), 2500), 200, 10000);
        int topK = (int) clamp(parseLong(ragKey(cfg, "ragtopk", "5"), 5), 1, 20);
        int maxChars = (int) clamp(parseLong(ragKey(cfg, "ragmaxchars", "1500"), 1500), 200, 4000);
        int circuitFailures = (int) Math.max(1, parseLong(ragKey(cfg, "ragcircuitfailures", "3"), 3));
        long circuitCooldownMs = Math.max(1000, parseLong(ragKey(cfg, "ragcircuitcooldownms", "60000"), 60000));
        String rerank = ragKey(cfg, "ragrerank", "default");
        if (!rerank.matches("(?i)(on|off|default)")) rerank = "default";
        String recallMode = ragKey(cfg, "ragrecallmode", "both");
        if (!recallMode.matches("(?i)(both|vector|fts)")) recallMode = "both";

        String token = System.getenv(TOKEN_ENV);
        if (token == null) token = "";
        token = token.trim();
        return new RagSettings(enabled, baseUrl, token, timeout, topK, maxChars,
                circuitFailures, circuitCooldownMs, rerank, recallMode);
    }

    private String execute(RagSettings s, long userId, String query) {
        if (!s.enabled()) return null;
        String baseUrl = s.baseUrl();
        if (baseUrl == null || baseUrl.isEmpty()) return null;
        baseUrl = baseUrl.replaceAll("/+$", "");
        String query_ = (query == null) ? "" : query;
        if (query_.isBlank()) return null;
        // 熔断期内直接返回，连请求都不发：检索服务已经挂了，让对话先跑起来更重要。
        if (System.currentTimeMillis() < skipUntilMs) return null;

        OkHttpClient client = clientFor(s.timeoutMs());
        try {
            ObjectNode body = mapper.createObjectNode();
            body.put("query", query_);
            body.put("top_k", s.topK());
            body.put("max_chars", s.maxChars());
            body.put("session_id", "qqbot");
            body.put("rerank", s.rerank());
            body.put("recall_mode", s.recallMode());
            if (userId > 0) {
                body.put("user_id", String.valueOf(userId));
            }
            Request.Builder builder = new Request.Builder()
                    .url(baseUrl + "/api/v1/retrieval/context")
                    .post(RequestBody.create(mapper.writeValueAsBytes(body), JSON));
            if (!s.token().isEmpty()) {
                // 没配 token 就完全不带这个头：本地部署通常不开鉴权，带个空头反而会被拒。
                builder.header("X-RAG-Token", s.token());
            }
            try (Response response = client.newCall(builder.build()).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    recordFailure(s.circuitFailures(), s.circuitCooldownMs(), "http=" + response.code());
                    return null;
                }
                JsonNode node = mapper.readTree(response.body().bytes());
                String context = node.path("context").asText("");
                recordSuccess();
                return context.isBlank() ? null : context;
            }
        } catch (Exception e) {
            recordFailure(s.circuitFailures(), s.circuitCooldownMs(), e.getMessage());
            return null;
        }
    }

    private OkHttpClient clientFor(long timeout) {
        if (timeout == timeoutMs) return http;
        // 超时是热更参数，而 OkHttp 建好就不能改，只能按新值重建；旧实例交给 GC。
        timeoutMs = timeout;
        return new OkHttpClient.Builder()
                .connectTimeout(timeout, TimeUnit.MILLISECONDS)
                .readTimeout(timeout, TimeUnit.MILLISECONDS)
                .writeTimeout(timeout, TimeUnit.MILLISECONDS)
                .build();
    }

    private void recordSuccess() {
        failureStreak.set(0);
        skipUntilMs = 0L;
    }

    private void recordFailure(int circuitFailures, long circuitCooldownMs, String reason) {
        int streak = failureStreak.incrementAndGet();
        if (streak >= circuitFailures) {
            skipUntilMs = System.currentTimeMillis() + circuitCooldownMs;
            // 触发后清零重计：冷却结束重新累计，避免一次网络抖动就把检索永久关掉。
            failureStreak.set(0);
            log.warn("RAG 连续失败 {} 次，熔断 {}s，期间直接回落普通对话: {}",
                    streak, circuitCooldownMs / 1000, reason);
        } else {
            log.warn("RAG 检索失败，回落普通对话 ({}/{}): {}", streak, circuitFailures, reason);
        }
    }

    private static long clamp(long v, long lo, long hi) {
        return Math.max(lo, Math.min(v, hi));
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return def;
        }
    }
}
