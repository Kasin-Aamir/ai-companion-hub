package com.zh.task;

import com.zh.agent.service.BlogApiClient;
import com.zh.agent.service.BlogApiClient.PostBrief;
import com.zh.client.QQMessageSender;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 博客新文章 QQ 播报（B1 博客联动，2026-11-07）：定时轮询博客公开 API /api/blog/posts，
 * 发现新文章（slug 不在 Redis 已见集合）→ 向 bot-config.json 配置的群/好友推送「新文章信号」。
 *
 * 设计要点：
 * - 单向只读，不直连 blog 表（博客易拆分铁律），博客拆分后改 blogApiUrl 即可；
 * - 防重：Redis {@link #SEEN_KEY} 记最近已见 slug（含 bot:state: 前缀，部署清 Redis 后自动重置）；
 * - 冷启动：Redis 无基线（首次启动/刚清库）只记录不推送，防止重启后把旧文章当新文章轰炸；
 * - 降级死命令：开关关 / 未配目标 / 接口失败 → 不推送不报错（铁律①②④）；
 * - 轮询间隔可配（clamp 15~1440 分钟），tick 每 60s 醒一次自查到点没有，改配置热生效。
 */
@Slf4j
@Service
public class BlogFeedService {

    /** 已见 slug 集合的 Redis 键（bot:state: 前缀，部署前清 bot:state:* 会一并重置） */
    static final String SEEN_KEY = "bot:state:blog:feed:last_seen";
    /** 已见集合容量上限（防 Redis 值无限膨胀） */
    static final int SEEN_CAP = 50;
    /** 单次轮询最多推送几篇（博客积压多篇时防刷屏） */
    static final int ANNOUNCE_MAX = 3;
    /** 单次拉取条数（取 10：足够覆盖 ANNOUNCE_MAX 新文 + 刷新已见集合） */
    private static final int FETCH_COUNT = 10;
    /** 间隔 clamp 边界 */
    static final int INTERVAL_MIN = 15;
    static final int INTERVAL_MAX = 1440;

    private final BlogApiClient blogApiClient;
    private final QQMessageSender sender;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;
    private final com.zh.pet.PetPushService petPush;
    private final com.zh.state.HistoryStore historyStore;

    /** 上次轮询时间戳（进程内记忆，重启后首轮即查） */
    private volatile Long lastPollAt;

    public BlogFeedService(BlogApiClient blogApiClient, QQMessageSender sender,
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
    @Scheduled(fixedDelay = 60_000, initialDelay = 120_000)
    public void tick() {
        if (!bot.isBlogFeedEnabled()) return;
        List<FeedTarget> targets = parseTargets(bot.getBlogFeedTargets());
        if (targets.isEmpty()) return; // 死命令：没配目标 = 永不推送
        if (!dueForPoll(lastPollAt, System.currentTimeMillis(), clampInterval(bot.getBlogFeedIntervalMinutes()))) {
            return;
        }
        lastPollAt = System.currentTimeMillis();
        pollAndAnnounce(targets);
    }

    /** 播报目标对应的会话 key（让她在对应会话里知道“我刚发过这条”） */
    private static String sessionKeyOf(FeedTarget t) {
        return "group".equals(t.type())
                ? com.zh.state.HistoryStore.sessionKeyOf(0L, true, t.id())
                : com.zh.state.HistoryStore.sessionKeyOf(t.id(), false, 0L);
    }

    /** 轮询 + 判新 + 推送；接口失败静默降级，下轮再试 */
    void pollAndAnnounce(List<FeedTarget> targets) {
        if (sender.skipIfOffline("博客播报")) return; // 掉线整轮跳过，恢复后下轮自然补发
        List<PostBrief> fetched = blogApiClient.fetchLatest(FETCH_COUNT);
        if (fetched == null) return; // 博客不可达：不发也不动基线（降级死命令）
        // 注意：空列表也是合法基线（博客刚清空），必须落键，否则部署后第一篇真文章会被当冷启动静默吞掉。

        boolean hasBaseline = Boolean.TRUE.equals(redis.hasKey(SEEN_KEY));
        Set<String> seen = readSeen();
        List<PostBrief> fresh = selectNew(fetched, seen, hasBaseline);
        redis.opsForValue().set(SEEN_KEY, mergeSeen(fetched, seen));

        if (fresh.isEmpty()) return;
        String siteBase = bot.getBlogSiteUrl();
        for (PostBrief p : fresh) {
            String text = renderAnnouncement(siteBase, p);
            for (FeedTarget t : targets) {
                boolean ok = "group".equals(t.type())
                        ? sender.sendGroup(t.id(), text)
                        : sender.sendPrivate(t.id(), text);
                if (!ok) log.warn("📢 博客播报投递失败: target={} post={}", t, p.slug());
                else historyStore.appendAssistant(sessionKeyOf(t),
                        "（我刚给" + ("group".equals(t.type()) ? "群里" : "主人") + "播报了博客更新：《" + p.title() + "》）");
            }
        }
        log.info("📢 博客新文章播报: {} 篇 → {} 个目标", fresh.size(), targets.size());
        // B8 桌宠联动：QQ 推送成功后给在线桌宠弹个气泡（桌宠不在线 broadcast 自静默）
        String petTitle = fresh.size() == 1
                ? (fresh.get(0).title() == null || fresh.get(0).title().isBlank() ? "一篇新文章" : fresh.get(0).title())
                : fresh.size() + " 篇新文章";
        petPush.onBlogEvent("post", petTitle);
    }

    // ===== 纯函数（铁律⑤，单测覆盖） =====

    /** 推送目标（group=群消息 / friend=私聊） */
    public record FeedTarget(String type, long id) {
    }

    /**
     * 解析目标配置串："group:123,friend:456"（逗号/分号/空白分隔，容错大小写与全角冒号）。
     * 非法片段忽略；全非法 → 空列表 = 功能不生效。
     */
    static List<FeedTarget> parseTargets(String raw) {
        List<FeedTarget> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String piece : raw.trim().split("[,，;；\\s]+")) {
            if (piece.isBlank()) continue;
            String[] kv = piece.trim().split("[:：]", 2);
            if (kv.length != 2) continue;
            String type = kv[0].trim().toLowerCase();
            long id;
            try {
                id = Long.parseLong(kv[1].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (id <= 0) continue;
            if ("group".equals(type) || "friend".equals(type)) out.add(new FeedTarget(type, id));
        }
        return out;
    }

    /**
     * 判新：fetched（API 已按最新在前排序）里 slug 不在已见集合的篇目。
     * 无基线（首次启动/部署清 Redis）→ 返回空（只建基线不推送）；slug 空白的条目跳过。
     */
    static List<PostBrief> selectNew(List<PostBrief> fetched, Set<String> seen, boolean hasBaseline) {
        List<PostBrief> out = new ArrayList<>();
        if (!hasBaseline) return out;
        for (PostBrief p : fetched) {
            if (p.slug() == null || p.slug().isBlank()) continue;
            if (!seen.contains(p.slug())) out.add(p);
            if (out.size() >= ANNOUNCE_MAX) break;
        }
        return out;
    }

    /**
     * 合并已见集合：本轮拉到的 slug（最新在前）∪ 旧集合，超 {@link #SEEN_CAP} 从尾部丢最旧。
     * 返回逗号拼接串（直接存 Redis）。
     */
    static String mergeSeen(List<PostBrief> fetched, Set<String> oldSeen) {
        List<String> ordered = new ArrayList<>();
        for (PostBrief p : fetched) {
            if (p.slug() != null && !p.slug().isBlank() && !ordered.contains(p.slug())) ordered.add(p.slug());
        }
        for (String s : oldSeen) {
            if (s != null && !s.isBlank() && !ordered.contains(s)) ordered.add(s);
        }
        while (ordered.size() > SEEN_CAP) ordered.remove(ordered.size() - 1);
        return String.join(",", ordered);
    }

    /** 新文章播报文案（单篇一条，标题+链接+浏览量） */
    static String renderAnnouncement(String siteBase, PostBrief post) {
        String site = BlogApiClient.normalizeSite(siteBase);
        String title = post.title() == null || post.title().isBlank() ? "（无题）" : post.title().trim();
        StringBuilder sb = new StringBuilder("📝 幽幽的博客更新啦！\n《").append(title).append("》");
        if (post.slug() != null && !post.slug().isBlank()) {
            sb.append('\n').append(site).append("/post.html?slug=").append(post.slug());
        }
        if (post.viewCount() != null) sb.append("\n（已有 👁 ").append(post.viewCount()).append(" 人看过）");
        return sb.toString();
    }

    /** 间隔 clamp 15~1440 分钟 */
    static long clampInterval(int minutes) {
        return Math.min(Math.max(minutes, INTERVAL_MIN), INTERVAL_MAX);
    }

    /** 到点判定：无记忆=到点；距上次 ≥ 间隔=到点 */
    static boolean dueForPoll(Long lastPollAt, long now, long intervalMinutes) {
        return lastPollAt == null || now - lastPollAt >= intervalMinutes * 60_000L;
    }

    // ===== Redis 读写 =====

    private Set<String> readSeen() {
        try {
            String raw = redis.opsForValue().get(SEEN_KEY);
            if (raw == null || raw.isBlank()) return Set.of();
            return new LinkedHashSet<>(Arrays.asList(raw.split(",")));
        } catch (Exception e) {
            log.warn("📢 博客播报读已见集合失败，当空处理: {}", e.getMessage());
            return Set.of();
        }
    }
}
