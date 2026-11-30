package com.zh.agent.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 博客情报客户端（B3 博客联动，2026-11-07）：调博客公开 API /api/blog/posts 拉最新已发布文章。
 * 只读 + 单向：bot 不直连 blog 表（博客易拆分铁律），博客拆分独立部署后改 bot-config.json
 * 的 blogApiUrl 指向新地址即可。开关/地址/条数全走配置（铁律②④）。
 * 调用失败 → 返回 null，MessageHandler 不消费消息自然回落 LLM（降级死命令）。
 */
@Slf4j
@Service
public class BlogApiClient {

    /** 「博客」指令单次返回条数上限（防配置误填超大值拖垮 QQ 消息） */
    static final int COUNT_MAX = 10;
    /** 标题展示最大长度（QQ 消息一行放不下太长的标题） */
    static final int TITLE_MAX = 30;

    private final QQBotProperties bot;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build();

    public BlogApiClient(QQBotProperties bot) {
        this.bot = bot;
    }

    /**
     * 拉最新 N 篇已发布文章（置顶优先、按发布时间倒序，博客 API 自己排好）。
     * @return 文章列表；接口失败 / success:false / 空列表返回 null（调用方回落 LLM）
     */
    public List<PostBrief> fetchLatest(int count) {
        String url = normalizeBase(bot.getBlogApiUrl()) + "/posts?page=1&size=" + clampCount(count);
        try {
            Request request = new Request.Builder().url(url).get().build();
            try (Response response = client.newCall(request).execute()) {
                String json = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    log.warn("📖 博客 API HTTP {}: {}", response.code(), url);
                    return null;
                }
                return parsePosts(json);
            }
        } catch (Exception e) {
            log.warn("📖 博客情报拉取失败，降级: {} ({})", e.getMessage(), url);
            return null;
        }
    }

    /**
     * 解析 /api/blog/posts 响应 → 文章简报列表（纯函数，单测覆盖）。
     * success:false / posts 缺失返回 null；单条字段缺失容错（title 空、viewCount null 都放行）。
     */
    static List<PostBrief> parsePosts(String json) throws Exception {
        Map<?, ?> map = new ObjectMapper().readValue(json, Map.class);
        if (!Boolean.TRUE.equals(map.get("success"))) return null;
        Object posts = map.get("posts");
        if (!(posts instanceof List<?> list)) return null;
        List<PostBrief> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> p)) continue;
            out.add(new PostBrief(
                    p.get("title") == null ? "" : String.valueOf(p.get("title")),
                    p.get("slug") == null ? "" : String.valueOf(p.get("slug")),
                    p.get("viewCount") instanceof Number n ? n.intValue() : null,
                    p.get("publishedAt") == null ? "" : String.valueOf(p.get("publishedAt"))));
        }
        return out;
    }

    /**
     * 文章列表 → QQ 消息文本（纯函数，单测覆盖）。
     * 站点地址归一（去尾斜杠，空落 https://example.com，与 BlogFeed 同款语义）。
     */
    public static String render(String siteBase, List<PostBrief> posts) {
        String site = normalizeSite(siteBase);
        StringBuilder sb = new StringBuilder("📖 幽幽的博客 · 最新 ").append(posts.size()).append(" 篇：");
        int i = 1;
        for (PostBrief p : posts) {
            sb.append('\n').append(i++).append(". ").append(truncateTitle(p.title()))
                    .append("（👁 ").append(p.viewCount() == null ? 0 : p.viewCount()).append('）');
            if (!p.publishedAt().isBlank()) sb.append(' ').append(p.publishedAt());
            if (!p.slug().isBlank()) sb.append('\n').append(site).append("/post.html?slug=").append(p.slug());
        }
        return sb.toString();
    }

    /** 条数 clamp 1~COUNT_MAX（纯函数，单测覆盖） */
    static int clampCount(int count) {
        return Math.min(Math.max(count, 1), COUNT_MAX);
    }

    /** 标题截断（超长补 …） */
    private static String truncateTitle(String title) {
        String t = title == null ? "" : title.trim();
        return t.length() > TITLE_MAX ? t.substring(0, TITLE_MAX) + "…" : t;
    }

    /** 站点 base 归一：去尾部斜杠；空/null 落 https://example.com（部署域名默认值可配覆盖） */
    public static String normalizeSite(String base) {
        if (base == null || base.isBlank()) return "https://example.com";
        String b = base.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    /** API base 归一：去尾部斜杠（保留用户配置的路径与端口） */
    private static String normalizeBase(String base) {
        String b = base == null ? "" : base.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    /** 文章简报（列表接口裁剪后的字段，不含正文） */
    public record PostBrief(String title, String slug, Integer viewCount, String publishedAt) {
    }

    /**
     * 拉最新 N 条愿望（许愿墙列表接口 /wishes，时间倒序，B7 新愿望播报用）。
     * 地址走 blogWishApiUrl（与 blogApiUrl 分开可配，铁律④）。
     * @return 愿望列表；接口失败 / success:false 返回 null（调用方降级不发）
     */
    public List<WishBrief> fetchLatestWishes(int count) {
        String url = normalizeBase(bot.getBlogWishApiUrl()) + "/wishes?page=1&size=" + clampCount(count);
        try {
            Request request = new Request.Builder().url(url).get().build();
            try (Response response = client.newCall(request).execute()) {
                String json = response.body() != null ? response.body().string() : "";
                if (!response.isSuccessful()) {
                    log.warn("🌟 许愿墙 API HTTP {}: {}", response.code(), url);
                    return null;
                }
                return parseWishes(json);
            }
        } catch (Exception e) {
            log.warn("🌟 许愿墙拉取失败，降级: {} ({})", e.getMessage(), url);
            return null;
        }
    }

    /**
     * 解析 /api/blog/wishes 响应 → 愿望简报列表（纯函数，单测覆盖）。
     * success:false / wishes 缺失返回 null；单条 id 非数字跳过（id 是判新依据，缺了没法判）。
     * blessCount 缺失按 0（老响应兼容，B9 周报"被祝福最多"用）。
     */
    static List<WishBrief> parseWishes(String json) throws Exception {
        Map<?, ?> map = new ObjectMapper().readValue(json, Map.class);
        if (!Boolean.TRUE.equals(map.get("success"))) return null;
        Object wishes = map.get("wishes");
        if (!(wishes instanceof List<?> list)) return null;
        List<WishBrief> out = new ArrayList<>();
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> w)) continue;
            if (!(w.get("id") instanceof Number n) || n.longValue() <= 0) continue;
            out.add(new WishBrief(
                    n.longValue(),
                    w.get("nickname") == null ? "" : String.valueOf(w.get("nickname")),
                    w.get("content") == null ? "" : String.valueOf(w.get("content")),
                    w.get("createdAt") == null ? "" : String.valueOf(w.get("createdAt")),
                    w.get("blessCount") instanceof Number b ? b.intValue() : 0));
        }
        return out;
    }

    /** 愿望简报（列表接口裁剪后的字段，id 供判新，blessCount 供 B9 周报） */
    public record WishBrief(long id, String nickname, String content, String createdAt, int blessCount) {
    }
}
