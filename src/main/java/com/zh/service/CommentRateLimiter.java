package com.zh.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 留言滑动窗口限频器（访客写接口防刷，纯逻辑无 Spring，单测 {@code CommentRateLimiterTest}）。
 * <p>
 * 每个 IP 维护一个最近时间戳队列：窗口内的请求次数达到上限即拒绝。
 * 只在内存里做（重启即清零）——防的是随手刷屏，不是定向攻击；key 数超阈值时顺手清扫过期队列防膨胀。
 */
public class CommentRateLimiter {

    /** key 数超过该值触发一次全量清扫（防被随机 IP 撑爆内存） */
    static final int SWEEP_THRESHOLD = 1024;

    private final int limit;
    private final long windowMs;
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public CommentRateLimiter(int limit, long windowMs) {
        this.limit = Math.max(1, limit);
        this.windowMs = Math.max(1, windowMs);
    }

    /** 取一次写配额：窗口内还有余量返回 true 并记账，满了返回 false */
    public boolean allow(String key, long nowMs) {
        if (key == null || key.isBlank()) {
            key = "unknown";
        }
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            evict(q, nowMs);
            if (q.size() >= limit) {
                return false;
            }
            q.addLast(nowMs);
        }
        if (hits.size() > SWEEP_THRESHOLD) {
            sweep(nowMs);
        }
        return true;
    }

    /** 清掉窗口外的时间戳 */
    private void evict(Deque<Long> q, long nowMs) {
        while (!q.isEmpty() && nowMs - q.peekFirst() >= windowMs) {
            q.pollFirst();
        }
    }

    /** 全量清扫：队列空了或整个 key 已滑出窗口的直接移除 */
    private void sweep(long nowMs) {
        hits.values().removeIf(q -> {
            synchronized (q) {
                evict(q, nowMs);
                return q.isEmpty();
            }
        });
    }

    /** 该 key 窗口内已用掉的配额（测试/排查用） */
    public int used(String key, long nowMs) {
        Deque<Long> q = hits.get(key);
        if (q == null) {
            return 0;
        }
        synchronized (q) {
            evict(q, nowMs);
            return q.size();
        }
    }
}
