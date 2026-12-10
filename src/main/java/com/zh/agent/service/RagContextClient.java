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
 * RAG 检索上下文客户端（知识库）。
 * <p>
 * 配置分两类，来源刻意不同：
 * <ul>
 *   <li><b>业务旋钮</b>（开关 / 地址 / 超时 / topK / 字符上限 / 熔断 / 重排 / 召回模式）：
 *       从 bot-config.json 热读（每次调用读文件，admin 后台保存后即时生效）。</li>
 *   <li><b>鉴权 Token（服务端密码）</b>：<b>不在 bot-config.json、不进后台</b>，只从服务端环境变量
 *       {@code RAG_TOKEN} 读取。它必须与 RAG 服务 {@code rag/.env.b} 的 {@code RAG_TOKEN} 一致；
 *       轮换时两处一起改。后台是给客户端用的业务面板，不承载基础设施密钥。</li>
 * </ul>
 * 关闭时行为与旧版完全一致；开启后检索失败必须静默回落普通对话，
 * 防止后端 RAG 服务不可用导致机器人整体不可用（功能降级约定）。
 * <p>
 * bot-config.json 里的 RAG 键（全部可热更，键名小写读取）：
 * <ul>
 *   <li>ragEnabled — 总开关（"true"/"false"）</li>
 *   <li>ragBaseUrl — RAG 服务地址</li>
 *   <li>ragTimeoutMs — 超时（毫秒）</li>
 *   <li>ragTopK — 返回条数</li>
 *   <li>ragMaxChars — 上下文最大字符数</li>
 *   <li>ragCircuitFailures — 熔断阈值</li>
 *   <li>ragCircuitCooldownMs — 熔断冷却（毫秒）</li>
 *   <li>ragRerank — 重排开关（"on"/"off"/"default"）</li>
 *   <li>ragRecallMode — 召回模式（"both"/"vector"/"fts"）</li>
 * </ul>
 */
@Component
public class RagContextClient {

    private static final Logger log = LoggerFactory.getLogger(RagContextClient.class);
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final String CONFIG_FILE = "bot-config.json";
    /** 服务端共享密钥的唯一来源：环境变量（与 rag/.env.b 的 RAG_TOKEN 一致）。 */
    private static final String TOKEN_ENV = "RAG_TOKEN";

    private final AtomicInteger failureStreak = new AtomicInteger();
    private volatile long skipUntilMs = 0L;
    private volatile long timeoutMs = 2500;
    private final OkHttpClient http;
    private final ObjectMapper mapper = new ObjectMapper();

    /** true = 线上模式（每次调用读 bot-config.json 旋钮 + 环境变量 token）；false = 测试注入模式。 */
    private final boolean runtime;
    // 测试注入模式的固定值（runtime=false 时使用）
    private final boolean tEnabled;
    private final String tBase;
    private final String tToken;
    private final long tTimeout;
    private final int tTopK;
    private final int tMaxChars;
    private final int tCircuitFailures;
    private final long tCircuitCooldown;

    /** 一次调用的配置快照。 */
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

    /** 测试构造：显式注入全部旋钮 + token，绕开文件/环境变量读取。 */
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

    /** 读 bot-config.json 里的 RAG 配置；文件缺失/解析失败用默认值。键名统一小写。 */
    private Map<String, String> loadRagConfig() {
        Map<String, String> cfg = new HashMap<>();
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

    /** 配置键名统一小写（bot-config.json 里可能是 ragEnabled/ragBaseUrl 等）。 */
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

    /**
     * @return 可直接注入 system 的上下文；不可用/无命中/异常时返回 null（调用方回落普通对话）
     */
    public String contextBlock(long userId, String query) {
        RagSettings s = runtime ? resolveRuntime() : new RagSettings(
                tEnabled, tBase, tToken, tTimeout, tTopK, tMaxChars,
                tCircuitFailures, tCircuitCooldown, "default", "both");
        return execute(s, userId, query);
    }

    /** 线上模式：旋钮读 bot-config.json，token 读服务端环境变量 RAG_TOKEN。 */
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
        // 鉴权 token 只来自服务端环境变量，绝不从 bot-config.json 读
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

    /** 超时热更：OkHttpClient 不可变，超时变了就重建（极少发生）。 */
    private OkHttpClient clientFor(long timeout) {
        if (timeout == timeoutMs) return http;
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
