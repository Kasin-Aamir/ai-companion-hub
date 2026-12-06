package com.zh.task;

import com.zh.agent.service.BlogApiClient;
import com.zh.agent.service.BlogApiClient.PostBrief;
import com.zh.agent.service.BlogApiClient.WishBrief;
import com.zh.client.QQMessageSender;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * 幽幽周报（B9 博客联动，2026-11-07）：每周日配置时刻向 master 推上周博客小结——
 * 新文章数 + 阅读增量 + 新愿望数 + 被祝福最多的一条。数据全部走博客公开 API（B3/B7 同源），
 * 单向只读，不直连 blog_ 表（易拆分铁律）。
 *
 * 设计要点：
 * - 时刻可配：blogWeeklyCron="HH:mm"（周报固定每周日该时刻触发；空 = 死命令永不推送）；
 * - 防重：Redis {@link #SENT_KEY_PREFIX}{yyyyMMdd} 记当天已发（bot:state: 前缀，部署清库自动重置）；
 * - 阅读增量：Redis 快照上次周报时的阅读总量，差值即增量；无快照（首跑）只报当前总量；
 * - 数据不足（接口失败/空）静默不发，下个 tick 分钟内重试，分钟过去自然放弃（同 B6）；
 * - 降级死命令：开关关 / 未配目标 / cron 空 → 永不推送（铁律①②④）；
 * - 默认关（低优先彩蛋功能），由主人在后台按需开启。
 */
@Slf4j
@Service
public class BlogWeeklyService {

    /** 周报已发防重键前缀：+ yyyyMMdd（bot:state: 前缀，部署前清 bot:state:* 会一并重置） */
    static final String SENT_KEY_PREFIX = "bot:state:blog:weekly:sent:";
    /** 阅读总量快照键（算周增量用；bot:state: 前缀，清库后首跑无基线只报总量） */
    static final String VIEW_SNAPSHOT_KEY = "bot:state:blog:weekly:view_snapshot";
    /** 防重键寿命（小时）：跨过周日再留余量 */
    static final int SENT_KEY_TTL_HOURS = 24 * 8;
    /** 聚合拉取条数（文章/愿望各拉 50：一周的量绰绰有余） */
    static final int FETCH_COUNT = 50;

    private final BlogApiClient blogApiClient;
    private final QQMessageSender sender;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;

    public BlogWeeklyService(BlogApiClient blogApiClient, QQMessageSender sender,
                             StringRedisTemplate redis, QQBotProperties bot) {
        this.blogApiClient = blogApiClient;
        this.sender = sender;
        this.redis = redis;
        this.bot = bot;
    }

    /** 每 60s 醒一次，自查是否到点（cron 可配热生效，不用重启） */
    @Scheduled(fixedDelay = 60_000, initialDelay = 150_000)
    public void tick() {
        if (!bot.isBlogWeeklyEnabled()) return;
        List<BlogFeedService.FeedTarget> targets = BlogFeedService.parseTargets(bot.getBlogWeeklyTargets());
        if (targets.isEmpty()) return; // 死命令：没配目标 = 永不推送
        LocalTime due = parseCron(bot.getBlogWeeklyCron());
        if (due == null) return; // 死命令：没配时刻 = 永不推送

        LocalDateTime now = LocalDateTime.now();
        if (now.getDayOfWeek() != DayOfWeek.SUNDAY) return; // 周报固定每周日
        if (!LocalTime.of(now.getHour(), now.getMinute()).equals(due)) return;
        String sentKey = SENT_KEY_PREFIX + now.toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        if (alreadySent(sentKey)) return;
        collectAndAnnounce(targets, sentKey);
    }

    /** 拉数据聚合 → 推送；全部目标投递成功才写防重键+快照（有失败 → 同分钟下轮重试） */
    void collectAndAnnounce(List<BlogFeedService.FeedTarget> targets, String sentKey) {
        if (sender.skipIfOffline("博客周报")) return; // 掉线整轮跳过，防重键不写、恢复后自然补发
        List<PostBrief> posts = blogApiClient.fetchLatest(FETCH_COUNT);
        List<WishBrief> wishes = blogApiClient.fetchLatestWishes(FETCH_COUNT);
        if (posts == null) posts = List.of(); // 博客接口挂：文章段降级为 0，愿望段照报
        if (wishes == null) wishes = List.of();

        LocalDate weekAgo = LocalDate.now().minusDays(7);
        long viewTotal = totalViews(posts);
        long lastSnapshot = readSnapshot();
        String text = renderWeekly(weekAgo, countRecentPosts(posts, weekAgo), viewTotal, lastSnapshot,
                countRecentWishes(wishes, weekAgo), topBlessedWish(wishes));

        boolean allOk = true;
        for (BlogFeedService.FeedTarget t : targets) {
            boolean ok = "group".equals(t.type())
                    ? sender.sendGroup(t.id(), text)
                    : sender.sendPrivate(t.id(), text);
            if (!ok) {
                allOk = false;
                log.warn("📊 周报投递失败: target={}", t);
            }
        }
        if (allOk) {
            markSent(sentKey);
            writeSnapshot(viewTotal);
            log.info("📊 幽幽周报已推送 → {} 个目标", targets.size());
        }
    }

    // ===== 纯函数（铁律⑤，单测覆盖） =====

    /**
     * 解析 blogWeeklyCron："HH:mm"（周报固定每周日该时刻）；非法/空白返回 null（死命令不推）。
     * 键名沿用任务发布的 blogWeeklyCron，值用简化格式（真 cron 5 段过重，周几天然是周日）。
     */
    static LocalTime parseCron(String raw) {
        if (raw == null || raw.isBlank()) return null;
        try {
            return LocalTime.parse(raw.trim(), DateTimeFormatter.ofPattern("HH:mm"));
        } catch (Exception e) {
            return null;
        }
    }

    /** 解析接口时间串（"2026-11-03 12:00:00" / "2026-11-03"）→ LocalDate；非法返回 null */
    static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) return null;
        String head = raw.trim().length() >= 10 ? raw.trim().substring(0, 10) : raw.trim();
        try {
            return LocalDate.parse(head, DateTimeFormatter.ofPattern("yyyy-MM-dd"));
        } catch (Exception e) {
            return null;
        }
    }

    /** 近 N 天（since 当天及之后）发布的新文章数；时间解析失败的条目不计 */
    static long countRecentPosts(List<PostBrief> posts, LocalDate since) {
        long n = 0;
        for (PostBrief p : posts) {
            LocalDate d = parseDate(p.publishedAt());
            if (d != null && !d.isBefore(since)) n++;
        }
        return n;
    }

    /** 近 N 天的新愿望数；时间解析失败的条目不计 */
    static long countRecentWishes(List<WishBrief> wishes, LocalDate since) {
        long n = 0;
        for (WishBrief w : wishes) {
            LocalDate d = parseDate(w.createdAt());
            if (d != null && !d.isBefore(since)) n++;
        }
        return n;
    }

    /** 阅读总量：Σ viewCount（null 视为 0） */
    static long totalViews(List<PostBrief> posts) {
        long sum = 0;
        for (PostBrief p : posts) {
            if (p.viewCount() != null) sum += p.viewCount();
        }
        return sum;
    }

    /** 被祝福最多的愿望（blessCount 最大且 >0）；没有返回 null */
    static WishBrief topBlessedWish(List<WishBrief> wishes) {
        WishBrief top = null;
        for (WishBrief w : wishes) {
            if (w.blessCount() <= 0) continue;
            if (top == null || w.blessCount() > top.blessCount()) top = w;
        }
        return top;
    }

    /** 阅读段文案：lastSnapshot<0（首跑无基线哨兵）只显总量，否则显 "+本周增量" */
    static String renderViewSection(long viewTotal, long lastSnapshot) {
        if (lastSnapshot < 0) return "👁 累计阅读 " + viewTotal + "（首次周报，暂无增量基线）";
        return "👁 累计阅读 " + viewTotal + "（本周 +" + Math.max(0, viewTotal - lastSnapshot) + "）";
    }

    /** 周报文案（纯函数，单测覆盖） */
    static String renderWeekly(LocalDate weekAgo, long newPosts, long viewTotal, long lastSnapshot,
                               long newWishes, WishBrief topWish) {
        StringBuilder sb = new StringBuilder("📊 幽幽的博客周报来啦～\n（")
                .append(weekAgo.format(DateTimeFormatter.ofPattern("M月d日")))
                .append(" 起）\n")
                .append("📝 新文章 ").append(newPosts).append(" 篇\n")
                .append(renderViewSection(viewTotal, lastSnapshot))
                .append('\n')
                .append("🌟 新愿望 ").append(newWishes).append(" 条");
        if (topWish != null) {
            String content = topWish.content() == null || topWish.content().isBlank()
                    ? "（空愿望）" : topWish.content().trim();
            sb.append("\n💖 最受欢迎的愿望：「").append(content)
                    .append("」×").append(topWish.blessCount());
        }
        sb.append("\n本周也要继续多多关照哦～");
        return sb.toString();
    }

    // ===== Redis 读写 =====

    private boolean alreadySent(String key) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(key));
        } catch (Exception e) {
            log.warn("📊 周报防重键读取失败，按未发处理: {}", e.getMessage());
            return false;
        }
    }

    private void markSent(String key) {
        try {
            redis.opsForValue().set(key, "1", Duration.ofHours(SENT_KEY_TTL_HOURS));
        } catch (Exception e) {
            log.warn("📊 周报防重键写入失败（可能重复一次）: {}", e.getMessage());
        }
    }

    /** 读上次快照；键缺失/脏数据返回 -1（首跑哨兵，只报总量） */
    private long readSnapshot() {
        try {
            String raw = redis.opsForValue().get(VIEW_SNAPSHOT_KEY);
            if (raw == null || raw.isBlank()) return -1L;
            return Long.parseLong(raw.trim());
        } catch (Exception e) {
            log.warn("📊 周报阅读快照读取失败，按首跑处理: {}", e.getMessage());
            return -1L;
        }
    }

    private void writeSnapshot(long viewTotal) {
        try {
            redis.opsForValue().set(VIEW_SNAPSHOT_KEY, String.valueOf(viewTotal));
        } catch (Exception e) {
            log.warn("📊 周报阅读快照写入失败（下周增量会偏大）: {}", e.getMessage());
        }
    }
}
