package com.zh.service;

import com.zh.config.QQBotProperties;
import com.zh.client.NapCatClient;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 依赖健康检查。
 *
 * <p>每项探测都有独立超时并区分必需/可选，是为了让一次体检在依赖挂掉时
 * 也能快速返回完整报告，而不是被某个慢依赖拖住整体耗时。
 */
@Slf4j
@Service
public class HealthCheckService {

    public record Item(String name, boolean ok, String detail, long ms, boolean optional) {
        public Item(String name, boolean ok, String detail, long ms) {
            this(name, ok, detail, ms, false);
        }
    }

    public record Report(boolean ok, long totalMs, List<Item> items) {
    }

    private static final long PROBE_TIMEOUT_MS = 1500;

    private final QQBotProperties bot;
    private final com.zh.config.TtsProperties tts;
    private final NapCatClient napCatClient;
    private final StringRedisTemplate redis;
    private final JdbcTemplate jdbcTemplate;
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(java.time.Duration.ofMillis(PROBE_TIMEOUT_MS))
            .readTimeout(java.time.Duration.ofMillis(PROBE_TIMEOUT_MS))
            .build();

    public HealthCheckService(QQBotProperties bot, com.zh.config.TtsProperties tts, NapCatClient napCatClient,
                              StringRedisTemplate redis, JdbcTemplate jdbcTemplate) {
        this.bot = bot;
        this.tts = tts;
        this.napCatClient = napCatClient;
        this.redis = redis;
        this.jdbcTemplate = jdbcTemplate;
    }

    public Report check() {
        long t0 = System.currentTimeMillis();
        List<Item> items = List.of(
                probeNapcat(), probeRedis(), probeMysql(), probeComfyui(), probeTts());
        return summarize(System.currentTimeMillis() - t0, items);
    }

    public static Report summarize(long totalMs, List<Item> items) {
        // 只让必需项决定整体结论：TTS/绘图挂掉时聊天仍可用，报告里标出来即可，不该整体判红。
        boolean allOk = items.stream().filter(i -> !i.optional()).allMatch(Item::ok);
        return new Report(allOk, totalMs, items);
    }

    public static boolean httpOk(int code) {
        // 3xx 也算活着：不少服务会把根路径 302 到登录页，只认 200 会把正常服务报成故障。
        return code >= 200 && code < 400;
    }

    private Item probeNapcat() {
        long t = System.currentTimeMillis();
        try {
            boolean open = napCatClient.wsOpen();
            return new Item("napcat", open, open ? "WebSocket 已连上 " + bot.getNapcatUrl() : "WebSocket 未连接",
                    System.currentTimeMillis() - t);
        } catch (Exception e) {
            return fail("napcat", t, e);
        }
    }

    private Item probeRedis() {
        long t = System.currentTimeMillis();
        try {
            String pong = redis.execute((RedisCallback<String>) conn -> conn.ping());
            return new Item("redis", "PONG".equals(pong), "ping → " + pong, System.currentTimeMillis() - t);
        } catch (Exception e) {
            return fail("redis", t, e);
        }
    }

    private Item probeMysql() {
        long t = System.currentTimeMillis();
        try {
            Integer one = jdbcTemplate.queryForObject("SELECT 1", Integer.class);
            return new Item("mysql", one != null && one == 1, "SELECT 1 → " + one, System.currentTimeMillis() - t);
        } catch (Exception e) {
            return fail("mysql", t, e);
        }
    }

    private Item probeComfyui() {
        long t = System.currentTimeMillis();

        if (!bot.isImageGenEnabled()) {
            return new Item("comfyui", true, "imageGenEnabled=false，未启用不探测", 0, true);
        }
        return httpProbe("comfyui", bot.getComfyuiUrl() + "/queue", t, true);
    }

    private Item probeTts() {
        long t = System.currentTimeMillis();
        String mode = tts.getMode() == null ? "" : tts.getMode().trim().toLowerCase();
        if (!"local".equals(mode) && !"preset".equals(mode)) {

            return new Item("tts", true, "ttsMode=" + (mode.isBlank() ? "cloud" : mode)
                    + "，本地 TTS 未启用（可选）", 0, true);
        }
        String url = tts.getLocalUrl();
        if (url == null || url.isBlank()) {
            return new Item("tts", true, "tts.localUrl 未配置，未启用不探测", 0, true);
        }
        return httpProbe("tts", url, t, true);
    }

    private Item httpProbe(String name, String url, long t0, boolean optional) {
        try {
            try (Response resp = http.newCall(new Request.Builder().url(url).build()).execute()) {
                boolean ok = httpOk(resp.code());
                return new Item(name, ok, "HTTP " + resp.code() + " ← " + url, System.currentTimeMillis() - t0, optional);
            }
        } catch (Exception e) {
            return fail(name, t0, e, optional);
        }
    }

    private Item fail(String name, long t0, Exception e) {
        return fail(name, t0, e, false);
    }

    private Item fail(String name, long t0, Exception e, boolean optional) {
        log.warn("体检项 {} 不通过: {}", name, e.toString());
        String msg = String.valueOf(e.getMessage());
        if (optional) {
            msg = "未连接（frp 服务未开，属可选；开启后恢复）: " + msg;
        }
        return new Item(name, false, msg.length() > 160 ? msg.substring(0, 160) : msg,
                System.currentTimeMillis() - t0, optional);
    }
}
