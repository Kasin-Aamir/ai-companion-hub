package com.zh.task;

import com.zh.agent.service.BlogApiClient;
import com.zh.agent.service.BlogApiClient.WishBrief;
import com.zh.client.QQMessageSender;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 许愿墙新愿望 QQ 播报（B7 博客联动，2026-11-07）：定时轮询博客公开 API /api/blog/wishes，
 * 发现新愿望（自增 id 大于 Redis 记录的已见最大 id）→ 向 bot-config.json 配置的群/好友推送，
 * 主人收到后可去许愿墙送祝福。实现完全复用 B1 {@link BlogFeedService} 的模式。
 *
 * 设计要点：
 * - 单向只读，不直连 blog_wish 表（博客易拆分铁律），地址走 blogWishApiUrl 可配；
 * - 防重：Redis {@link #SEEN_KEY} 记已见最大愿望 id（bot:state: 前缀，部署清 Redis 自动重置）；
 * - 冷启动：Redis 无基线只记 id 不推送，防止重启后把旧愿望当新愿望轰炸；
 * - 降级死命令：开关关 / 未配目标 / 接口失败 → 不推送不报错（铁律①②④）；
 * - 轮询间隔可配（clamp 15~1440 分钟），tick 每 60s 醒一次自查到点，改配置热生效；
 * - 目标解析/间隔 clamp 直接复用 B1 的纯函数（同包，不重复造轮子）。
 */
@Slf4j
@Service
public class BlogWishFeedService {

    /** 已见最大愿望 id 的 Redis 键（bot:state: 前缀，部署前清 bot:state:* 会一并重置） */
    static final String SEEN_KEY = "bot:state:blog:wish:feed:last_seen";
    /** 单次轮询最多推送几条（愿望积压多条时防刷屏） */
    static final int ANNOUNCE_MAX = 3;
    /** 单次拉取条数（足够覆盖 ANNOUNCE_MAX 新愿望；许愿频率远低于发文，10 绰绰有余） */
    private static final int FETCH_COUNT = 10;

    private final BlogApiClient blogApiClient;
    private final QQMessageSender sender;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;
    private final com.zh.pet.PetPushService petPush;
    private final com.zh.state.HistoryStore historyStore;

    /** 上次轮询时间戳（进程内记忆，重启后首轮即查） */
    private volatile Long lastPollAt;

    public BlogWishFeedService(BlogApiClient blogApiClient, QQMessageSender sender,
                               StringRedisTemplate redis, QQBotProperties bot,
                               com.zh.pet.PetPushService petPush,
                               com.zh.state.HistoryStore historyStore) {
        this.blogApiClient = blogApiClient;
        this.sender = sender;
        this.redis = redis;
        this.bot = bot;
        this.petPush = petPush;
        this.historyStore = historyStore;
    }

    /** 每 60s 醒一次，自查是否到点（间隔可配热生效，不用重启） */
    @Scheduled(fixedDelay = 60_000, initialDelay = 180_000)
    public void tick() {
        if (!bot.isBlogWishFeedEnabled()) return;
        List<BlogFeedService.FeedTarget> targets = BlogFeedService.parseTargets(bot.getBlogWishFeedTargets());
        if (targets.isEmpty()) return; // 死命令：没配目标 = 永不推送
        if (!BlogFeedService.dueForPoll(lastPollAt, System.currentTimeMillis(),
                BlogFeedService.clampInterval(bot.getBlogWishFeedIntervalMinutes()))) {
            return;
        }
        lastPollAt = System.currentTimeMillis();
        pollAndAnnounce(targets);
    }

    /** 轮询 + 按 id 判新 + 推送；接口失败静默降级，下轮再试 */
    void pollAndAnnounce(List<BlogFeedService.FeedTarget> targets) {
        if (sender.skipIfOffline("许愿墙播报")) return; // 掉线整轮跳过，恢复后下轮自然补发
        List<WishBrief> fetched = blogApiClient.fetchLatestWishes(FETCH_COUNT);
        if (fetched == null) return; // 许愿墙不可达：不发也不建基线（降级死命令）
        // 注意：空列表也是合法基线（许愿墙刚清空/没人许愿），必须落键，
        // 否则部署后第一条真愿望会被当冷启动基线静默吞掉不播报。

        boolean hasBaseline = Boolean.TRUE.equals(redis.hasKey(SEEN_KEY));
        long maxSeen = readMaxSeen();
        List<WishBrief> fresh = selectNew(fetched, maxSeen, hasBaseline);
        redis.opsForValue().set(SEEN_KEY, String.valueOf(maxWishId(fetched, maxSeen)));

        if (fresh.isEmpty()) return;
        String siteBase = bot.getBlogSiteUrl();
        for (WishBrief w : fresh) {
            String text = renderAnnouncement(siteBase, w);
            for (BlogFeedService.FeedTarget t : targets) {
                boolean ok = "group".equals(t.type())
                        ? sender.sendGroup(t.id(), text)
                        : sender.sendPrivate(t.id(), text);
                if (!ok) log.warn("🌟 愿望播报投递失败: target={} wishId={}", t, w.id());
                else historyStore.appendAssistant(sessionKeyOf(t),
                        "（我刚给" + ("group".equals(t.type()) ? "群里" : "主人") + "播报了许愿墙的新愿望：「" + w.content() + "」）");
            }
        }
        log.info("🌟 许愿墙新愿望播报: {} 条 → {} 个目标", fresh.size(), targets.size());
        // B8 桌宠联动：QQ 推送成功后给在线桌宠弹个气泡（桌宠不在线 broadcast 自静默）
        petPush.onBlogEvent("wish", fresh.get(0).content());
    }

    /** 播报目标对应的会话 key */
    private static String sessionKeyOf(BlogFeedService.FeedTarget t) {
        return "group".equals(t.type())
                ? com.zh.state.HistoryStore.sessionKeyOf(0L, true, t.id())
                : com.zh.state.HistoryStore.sessionKeyOf(t.id(), false, 0L);
    }

    // ===== 纯函数（铁律⑤，单测覆盖） =====

    /**
     * 判新：fetched（API 已按时间倒序）里 id 大于已见最大值的条目。
     * 无基线（首次启动/部署清 Redis）→ 返回空（只建基线不推送）。
     */
    static List<WishBrief> selectNew(List<WishBrief> fetched, long maxSeen, boolean hasBaseline) {
        List<WishBrief> out = new ArrayList<>();
        if (!hasBaseline) return out;
        for (WishBrief w : fetched) {
            if (w.id() > maxSeen) out.add(w);
            if (out.size() >= ANNOUNCE_MAX) break;
        }
        return out;
    }

    /** 已见最大 id：本轮拉到的最大 id ∪ 旧值（API 列表已倒序，理论上首位最大，仍取 max 兜乱序） */
    static long maxWishId(List<WishBrief> fetched, long oldMax) {
        long max = oldMax;
        for (WishBrief w : fetched) {
            if (w.id() > max) max = w.id();
        }
        return max;
    }

    /** 新愿望播报文案（昵称+内容+许愿墙链接，引导主人去送祝福） */
    static String renderAnnouncement(String siteBase, WishBrief wish) {
        String site = BlogApiClient.normalizeSite(siteBase);
        String nickname = wish.nickname() == null || wish.nickname().isBlank()
                ? "一位路过的旅人" : wish.nickname().trim();
        String content = wish.content() == null || wish.content().isBlank()
                ? "（愿望内容为空）" : wish.content().trim();
        return "🌟 许愿墙有新愿望啦！\n「" + content + "」\n—— " + nickname
                + "\n去送个祝福：" + site + "/v2/wish.html";
    }

    // ===== Redis 读写 =====

    /** 读已见最大 id；键缺失/脏数据按 0（配合 hasBaseline 判冷启动） */
    private long readMaxSeen() {
        try {
            String raw = redis.opsForValue().get(SEEN_KEY);
            if (raw == null || raw.isBlank()) return 0L;
            return Long.parseLong(raw.trim());
        } catch (Exception e) {
            log.warn("🌟 愿望播报读已见 id 失败，按 0 处理: {}", e.getMessage());
            return 0L;
        }
    }
}
