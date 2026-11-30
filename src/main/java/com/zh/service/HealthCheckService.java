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
 * 后台服务体检（§15.5 运维小工具，2026-11-06）：一条 GET 摸清五个依赖的死活。
 * <p>
 * 纯函数（铁律⑤配单测）只管聚合与判定；探针本身吞一切异常——体检就是为"坏了"而生的，
 * 任何一项挂掉都不能让接口 500。短超时（1.5s），探针串行（都是本机，挂也挂得快）。
 */
@Slf4j
@Service
public class HealthCheckService {

    /** 单项体检结果（optional=true 表示本机 frp 服务，没开不算后端故障） */
    public record Item(String name, boolean ok, String detail, long ms, boolean optional) {
        public Item(String name, boolean ok, String detail, long ms) {
            this(name, ok, detail, ms, false);
        }
    }

    /** 整卷：ok = 全部项都过；totalMs = 串行探针总耗时 */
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

    /** 跑一整轮体检（永不抛异常） */
    public Report check() {
        long t0 = System.currentTimeMillis();
        List<Item> items = List.of(
                probeNapcat(), probeRedis(), probeMysql(), probeComfyui(), probeTts());
        return summarize(System.currentTimeMillis() - t0, items);
    }

    /** 纯函数：聚合整卷（必填项全过才 ok；可选的本机 frp 服务未开不算失败） */
    public static Report summarize(long totalMs, List<Item> items) {
        boolean allOk = items.stream().filter(i -> !i.optional()).allMatch(Item::ok);
        return new Report(allOk, totalMs, items);
    }

    /** 纯函数：HTTP 状态码 → 存活判定（2xx/3xx 算活） */
    public static boolean httpOk(int code) {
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
        // 本机 ComfyUI 通过 frp 挂到服务器 8188；没开属正常，标为可选，不拉红整卷
        if (!bot.isImageGenEnabled()) {
            return new Item("comfyui", true, "imageGenEnabled=false，未启用不探测", 0, true);
        }
        return httpProbe("comfyui", bot.getComfyuiUrl() + "/queue", t, true);
    }

    private Item probeTts() {
        long t = System.currentTimeMillis();
        String mode = tts.getMode() == null ? "" : tts.getMode().trim().toLowerCase();
        if (!"local".equals(mode) && !"preset".equals(mode)) {
            // cloud 模式（含未填云端参数时的降级状态）不探测本地 TTS，避免本机没开就报错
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

    private Item fail(String name, long t0, Exception e, boolean optional) {        log.warn("体检项 {} 不通过: {}", name, e.toString());
        String msg = String.valueOf(e.getMessage());
        if (optional) {
            msg = "未连接（本机 frp/服务未开，属可选；开启后恢复）: " + msg;
        }
        return new Item(name, false, msg.length() > 160 ? msg.substring(0, 160) : msg,
                System.currentTimeMillis() - t0, optional);
    }
}
