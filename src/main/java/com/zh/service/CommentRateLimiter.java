package com.zh.service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 按键的滑动窗口限频。
 *
 * <p>用双端队列记录命中时间并定期清扫，是为了在内存可控的前提下
 * 实现精确窗口限频，而不是依赖固定窗口带来的边界突刺。
 */
public class CommentRateLimiter {

    static final int SWEEP_THRESHOLD = 1024;

    private final int limit;
    private final long windowMs;
    private final Map<String, Deque<Long>> hits = new ConcurrentHashMap<>();

    public CommentRateLimiter(int limit, long windowMs) {
        this.limit = Math.max(1, limit);
        this.windowMs = Math.max(1, windowMs);
    }

    public boolean allow(String key, long nowMs) {
        if (key == null || key.isBlank()) {
            key = "unknown";
        }
        Deque<Long> q = hits.computeIfAbsent(key, k -> new ArrayDeque<>());
        // 只锁单个键的队列：不同来源之间互不阻塞，避免一把大锁把并发打回串行。
        synchronized (q) {
            evict(q, nowMs);
            if (q.size() >= limit) {
                return false;
            }
            q.addLast(nowMs);
        }
        if (hits.size() > SWEEP_THRESHOLD) {
            // 键数量过千才清扫：每次请求都遍历全表，会把限频本身变成性能瓶颈。
            sweep(nowMs);
        }
        return true;
    }

    private void evict(Deque<Long> q, long nowMs) {
        while (!q.isEmpty() && nowMs - q.peekFirst() >= windowMs) {
            q.pollFirst();
        }
    }

    private void sweep(long nowMs) {
        hits.values().removeIf(q -> {
            synchronized (q) {
                evict(q, nowMs);
                return q.isEmpty();
            }
        });
    }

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
