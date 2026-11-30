package com.zh.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 博客幽幽投喂公开 API（example.com v2 前台调用，nginx /api/ 反代，无需鉴权）。
 * 全站今日投喂总数走 Redis 原子 INCR，key 按天分片、次日自动过期，无表结构。
 * 独立模块：/api/blog/ghost/feed/**，不依赖 blog_post，异常统一兜成 {success:false} 不影响 bot 主链路。
 */
@Slf4j
@RestController
@RequestMapping("/api/blog/ghost/feed")
public class BlogGhostFeedController {

    private static final String KEY_PREFIX = "bot:blog:ghost:feed:";
    private static final Duration KEY_TTL = Duration.ofDays(2);

    private final StringRedisTemplate redis;

    public BlogGhostFeedController(StringRedisTemplate redis) {
        this.redis = redis;
    }

    private String todayKey() {
        return KEY_PREFIX + LocalDate.now();
    }

    /** 投喂 +1：POST /api/blog/ghost/feed，返回全站今日总数 */
    @PostMapping
    public Map<String, Object> feed() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String key = todayKey();
            Long today = redis.opsForValue().increment(key);
            if (today != null && today == 1L) {
                redis.expire(key, KEY_TTL);
            }
            result.put("success", true);
            result.put("today", today == null ? 0L : today);
        } catch (Exception e) {
            log.warn("[blog-ghost-feed] 计数失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "投喂统计暂不可用");
        }
        return result;
    }

    /** 查询全站今日总数：GET /api/blog/ghost/feed/stats */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String v = redis.opsForValue().get(todayKey());
            result.put("success", true);
            result.put("today", v == null ? 0L : Long.parseLong(v));
        } catch (Exception e) {
            log.warn("[blog-ghost-feed] 查询失败: {}", e.getMessage());
            result.put("success", false);
            result.put("today", 0L);
        }
        return result;
    }
}
