package com.zh.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.TimeUnit;

/**
 * 许愿接口客户端与每日次数限制。
 *
 * <p>次数用 Redis 按天计数并设过期，既避免用户跨天被误限，
 * 也不需要额外的清理任务去重置。
 */
@Slf4j
@Service
public class WishApiClient {

    static final int DAILY_LIMIT_MIN = 1;
    static final int DAILY_LIMIT_MAX = 10;

    static final int CONTENT_MAX = 100;

    static final int NICKNAME_MAX = 12;

    static final String[] COLORS = {"pink", "blue", "lavender", "mint"};

    static final String NICKNAME_FALLBACK = "QQ…%04d";

    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final QQBotProperties bot;
    private final StringRedisTemplate redis;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build();

    public WishApiClient(QQBotProperties bot, StringRedisTemplate redis) {
        this.bot = bot;
        this.redis = redis;
    }

    static String countKey(long userId, LocalDate day) {
        return "bot:state:blog:wish:" + userId + ":" + day.format(DAY);
    }

    public enum ResultKind { OK, LIMIT, FAIL }

    public record WishResult(ResultKind kind, Integer wishId) {
    }

    public WishResult wish(long userId, String nickname, String content) {
        int limit = clampLimit(bot.getBlogWishDailyLimit());
        if (getUsed(userId, LocalDate.now()) >= limit) return new WishResult(ResultKind.LIMIT, null);
        ResultKind kind = postWish(nickname, content);
        if (kind == ResultKind.OK) {
            try {
                String key = countKey(userId, LocalDate.now());
                redis.opsForValue().increment(key);
                // 过期给 25 小时：跨过零点也不会把当天的计数提前清掉。
                redis.expire(key, Duration.ofHours(25));
            } catch (Exception e) {
                log.warn("许愿计数失败（不影响本次回执）: {}", e.getMessage());
            }
        }
        return new WishResult(kind, null);
    }

    ResultKind postWish(String nickname, String content) {
        String url = normalizeBase(bot.getBlogWishApiUrl()) + "/wishes";
        try {
            String body = new ObjectMapper().writeValueAsString(java.util.Map.of(
                    "nickname", nickname == null ? "" : nickname,
                    "content", content,
                    "color", pickColor(content)));
            Request request = new Request.Builder().url(url)
                    .post(RequestBody.create(body, JSON)).build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful()) {
                    log.warn("许愿墙 API HTTP {}: {}", response.code(), url);
                    return ResultKind.FAIL;
                }
                String json = response.body() != null ? response.body().string() : "";
                return parseResult(json);
            }
        } catch (Exception e) {
            log.warn("许愿墙投递失败，降级: {} ({})", e.getMessage(), url);
            return ResultKind.FAIL;
        }
    }

    ResultKind parseResult(String json) {
        try {
            java.util.Map<?, ?> map = new ObjectMapper().readValue(json, java.util.Map.class);
            if (!Boolean.TRUE.equals(map.get("success"))) return ResultKind.FAIL;
            return ResultKind.OK;
        } catch (Exception e) {
            return ResultKind.FAIL;
        }
    }

    public int getUsed(long userId, LocalDate day) {
        try {
            String v = redis.opsForValue().get(countKey(userId, day));
            return v == null ? 0 : Math.max(0, Integer.parseInt(v));
        } catch (Exception e) {
            // 读失败按 0 次算：宁可多放行一次，也别因为缓存抖动让人许不了愿。
            return 0;
        }
    }

    public static int clampLimit(int limit) {
        return Math.min(Math.max(limit, DAILY_LIMIT_MIN), DAILY_LIMIT_MAX);
    }

    static String truncateContent(String content) {
        String t = content == null ? "" : content.trim();
        return t.length() > CONTENT_MAX ? t.substring(0, CONTENT_MAX) + "…" : t;
    }

    public static String normalizeNickname(String nickname, long userId) {
        return normalizeNickname(nickname, null, userId);
    }

    public static String normalizeNickname(String explicit, String qqNickname, long userId) {
        // 优先显式昵称，其次 QQ 昵称，最后「幽幽的朋友XXXX」：许愿墙是公开页，不能露出真实账号。
        String t = explicit == null ? "" : explicit.trim();
        if (t.isEmpty() && qqNickname != null) {
            String q = qqNickname.trim();
            if (!q.isEmpty() && !"Unknown".equalsIgnoreCase(q)) t = q;
        }
        if (t.isEmpty()) t = String.format(NICKNAME_FALLBACK, userId % 10000);
        return t.length() > NICKNAME_MAX ? t.substring(0, NICKNAME_MAX) : t;
    }

    static String pickColor(String content) {
        // 颜色由内容散列决定：同一句话重复贴还是同一张便签，墙上不会忽红忽蓝。
        int h = content == null ? 0 : content.hashCode();
        return COLORS[Math.floorMod(h, COLORS.length)];
    }

    public String wishWallUrl() {
        return normalizeSite(bot.getBlogSiteUrl()) + "/v2/wish.html";
    }

    public static String renderReply(String wallUrl, String content, int remaining) {
        return "🌟 许愿成功！幽幽把你的小心愿贴上许愿墙啦～\n✨ " + truncateContent(content)
                + "\n📍 " + wallUrl + "\n（今天还能许 " + Math.max(0, remaining) + " 个愿）";
    }

    public static String renderLimitReply(int limit) {
        return "今天的愿望额度用完啦，明天再来许愿嘛～（每日 " + limit + " 个）";
    }

    public static String renderHintReply(int limit) {
        return "想许愿呀？跟我说「许愿 你的愿望」就好啦，比如「许愿 希望明天不掉头发」，"
                + "我就帮你贴上许愿墙～（每日 " + Math.max(1, limit) + " 个）";
    }

    public static boolean isBareWish(String raw) {
        if (raw == null) return false;
        return raw.trim().matches("许愿[\\s!！？?。,，~～]*");
    }

    public record WishInput(String nickname, String content) {
    }

    public static WishInput parseInput(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = WISH_INPUT.matcher(raw.trim());
        if (!m.matches()) return null;
        String nickname = m.group(1);
        String content = m.group(2) == null ? "" : m.group(2).trim();
        if (content.isEmpty()) return null;
        return new WishInput(nickname, content);
    }

    private static final java.util.regex.Pattern WISH_INPUT =
            java.util.regex.Pattern.compile("许愿\\s*(?:([^:：]{1,12})[:：])?\\s*(.+)");

    private static String normalizeSite(String base) {
        if (base == null || base.isBlank()) return "https://example.com";
        String b = base.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private static String normalizeBase(String base) {
        String b = base == null ? "" : base.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }
}
