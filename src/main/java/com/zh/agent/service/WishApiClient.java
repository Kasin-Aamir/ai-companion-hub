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
 * 博客许愿墙客户端（B2 QQ 许愿直达，2026-11-07）：把 QQ 侧「许愿 xxx」投递到博客许愿墙 API。
 *
 * 契约（2026-11-07 与 BlogWishController 实际实现对齐）：
 *   POST {blogWishApiUrl}/wishes   body: {"nickname":"..","content":"..","color":"pink"}
 *   响应: {"success":true,"wish":{...}} / {"success":false,"msg":".."}（只看 success 字段）
 * 只写不读 + 地址可配（铁律②④），不直连 blog 表（博客易拆分铁律）。
 * 接口 404/失败 → 指令不消费回落 LLM（降级死命令，T3 上线前行为=没这功能）。
 * 防刷：Redis bot:state:blog:wish:{userId}:{yyyyMMdd} 日计数（铁律⑤纯逻辑单测覆盖判定）。
 */
@Slf4j
@Service
public class WishApiClient {

    /** 每日上限 clamp 边界 */
    static final int DAILY_LIMIT_MIN = 1;
    static final int DAILY_LIMIT_MAX = 10;
    /** 愿望内容最大长度（许愿墙卡片放不下长文） */
    static final int CONTENT_MAX = 100;
    /** 昵称最大长度 */
    static final int NICKNAME_MAX = 12;
    /** 卡片颜色池（与 T3 前端色板对齐，超出随机落回池内） */
    static final String[] COLORS = {"pink", "blue", "lavender", "mint"};

    /** 昵称默认兜底（用户没报昵称时用 QQ 号尾号拼一个，防撞且不暴露全号） */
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

    /** 已用次数的 Redis 键（bot:state: 前缀，部署清库自动重置） */
    static String countKey(long userId, LocalDate day) {
        return "bot:state:blog:wish:" + userId + ":" + day.format(DAY);
    }

    /** 提交结果三态 */
    public enum ResultKind { OK, LIMIT, FAIL }

    /** wish() 的结果（kind + 附加 wishId，接口给就带） */
    public record WishResult(ResultKind kind, Integer wishId) {
    }

    /**
     * 许愿入口：限频检查 → POST 许愿墙 API → 记账。
     * LIMIT / FAIL 由调用方分别处理（限频发提示并消费消息，失败不消费回落 LLM）。
     */
    public WishResult wish(long userId, String nickname, String content) {
        int limit = clampLimit(bot.getBlogWishDailyLimit());
        if (getUsed(userId, LocalDate.now()) >= limit) return new WishResult(ResultKind.LIMIT, null);
        ResultKind kind = postWish(nickname, content);
        if (kind == ResultKind.OK) {
            try {
                String key = countKey(userId, LocalDate.now());
                redis.opsForValue().increment(key);
                redis.expire(key, Duration.ofHours(25));
            } catch (Exception e) {
                log.warn("🌟 许愿计数失败（不影响本次回执）: {}", e.getMessage());
            }
        }
        return new WishResult(kind, null);
    }

    /**
     * POST 许愿到许愿墙 API；接口任何失败返回 FAIL（死命令：不投递不报错）。
     */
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
                    log.warn("🌟 许愿墙 API HTTP {}: {}", response.code(), url);
                    return ResultKind.FAIL;
                }
                String json = response.body() != null ? response.body().string() : "";
                return parseResult(json);
            }
        } catch (Exception e) {
            log.warn("🌟 许愿墙投递失败，降级: {} ({})", e.getMessage(), url);
            return ResultKind.FAIL;
        }
    }

    /**
     * 解析许愿墙响应（纯函数，单测覆盖）：{"success":true,"id":1} → OK；
     * success:false / 解析失败 → FAIL。
     */
    ResultKind parseResult(String json) {
        try {
            java.util.Map<?, ?> map = new ObjectMapper().readValue(json, java.util.Map.class);
            if (!Boolean.TRUE.equals(map.get("success"))) return ResultKind.FAIL;
            return ResultKind.OK;
        } catch (Exception e) {
            return ResultKind.FAIL;
        }
    }

    /** 今日已用次数（Redis 异常按 0 处理，宁可多给一次许愿机会也不误伤） */
    public int getUsed(long userId, LocalDate day) {
        try {
            String v = redis.opsForValue().get(countKey(userId, day));
            return v == null ? 0 : Math.max(0, Integer.parseInt(v));
        } catch (Exception e) {
            return 0;
        }
    }

    /** 限频 clamp 1~10 */
    public static int clampLimit(int limit) {
        return Math.min(Math.max(limit, DAILY_LIMIT_MIN), DAILY_LIMIT_MAX);
    }

    /** 内容裁剪（超长截断，防刷长文） */
    static String truncateContent(String content) {
        String t = content == null ? "" : content.trim();
        return t.length() > CONTENT_MAX ? t.substring(0, CONTENT_MAX) + "…" : t;
    }

    /** 昵称归一：空落 QQ 尾号兜底；超长截断 */
    public static String normalizeNickname(String nickname, long userId) {
        return normalizeNickname(nickname, null, userId);
    }

    /** 昵称归一：显式昵称 > QQ 昵称 > QQ 尾号兜底；超长截断。 */
    public static String normalizeNickname(String explicit, String qqNickname, long userId) {
        String t = explicit == null ? "" : explicit.trim();
        if (t.isEmpty() && qqNickname != null) {
            String q = qqNickname.trim();
            if (!q.isEmpty() && !"Unknown".equalsIgnoreCase(q)) t = q;
        }
        if (t.isEmpty()) t = String.format(NICKNAME_FALLBACK, userId % 10000);
        return t.length() > NICKNAME_MAX ? t.substring(0, NICKNAME_MAX) : t;
    }

    /** 卡片颜色：内容 hash 落颜色池（同一愿望颜色稳定，不真随机） */
    static String pickColor(String content) {
        int h = content == null ? 0 : content.hashCode();
        return COLORS[Math.floorMod(h, COLORS.length)];
    }

    /** 许愿墙页面地址（v2 入口，站点地址复用 blogSiteUrl 归一） */
    public String wishWallUrl() {
        return normalizeSite(bot.getBlogSiteUrl()) + "/v2/wish.html";
    }

    /** 回执文案（纯函数，单测覆盖） */
    public static String renderReply(String wallUrl, String content, int remaining) {
        return "🌟 许愿成功！幽幽把你的小心愿贴上许愿墙啦～\n✨ " + truncateContent(content)
                + "\n📍 " + wallUrl + "\n（今天还能许 " + Math.max(0, remaining) + " 个愿）";
    }

    /** 限频提示文案（纯函数，单测覆盖） */
    public static String renderLimitReply(int limit) {
        return "今天的愿望额度用完啦，明天再来许愿嘛～（每日 " + limit + " 个）";
    }

    /** 格式提示文案（纯函数，单测覆盖）：光杆「许愿」时引导正确用法 */
    public static String renderHintReply(int limit) {
        return "想许愿呀？跟我说「许愿 你的愿望」就好啦，比如「许愿 希望明天不掉头发」，"
                + "我就帮你贴上许愿墙～（每日 " + Math.max(1, limit) + " 个）";
    }

    /**
     * 光杆许愿指令（纯函数，单测覆盖）：消息只有「许愿」二字（后面顶多跟空白/标点）。
     * 2026-11-07 B5 真机教训：光杆许愿静默回落 LLM，幽幽胡说"帮你许愿"却不贴墙——
     * 改为发格式提示并消费消息。前置聊天里的"想许愿"不算（必须以「许愿」开头）。
     */
    public static boolean isBareWish(String raw) {
        if (raw == null) return false;
        return raw.trim().matches("许愿[\\s!！？?。,，~～]*");
    }

    /** 「许愿 xxx」输入解析结果（nickname 可为 null） */
    public record WishInput(String nickname, String content) {
    }

    /**
     * 解析「许愿 xxx」消息（纯函数，单测覆盖）。
     * 语法：许愿 [昵称：]内容 —— 昵称段可选（≤12 字、后跟冒号），剩下全是愿望内容。
     * 必须以「许愿」开头（前置聊天里的"想许愿"不误触发）；内容为空返回 null（不消费，回落 LLM）。
     */
    public static WishInput parseInput(String raw) {
        if (raw == null) return null;
        java.util.regex.Matcher m = WISH_INPUT.matcher(raw.trim());
        if (!m.matches()) return null;
        String nickname = m.group(1);
        String content = m.group(2) == null ? "" : m.group(2).trim();
        if (content.isEmpty()) return null;
        return new WishInput(nickname, content);
    }

    /** 指令匹配：许愿开头 + 可选昵称段 + 非空内容 */
    private static final java.util.regex.Pattern WISH_INPUT =
            java.util.regex.Pattern.compile("许愿\\s*(?:([^:：]{1,12})[:：])?\\s*(.+)");

    /** API base 归一：去尾部斜杠（保留用户配置的路径与端口） */
    /** 站点地址归一：去尾部斜杠 */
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
