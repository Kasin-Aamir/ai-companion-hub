package com.zh.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 消息去重闸。
 *
 * <p>先用 Redis 原子占位，再退回本地集合兜底，是为了在 Redis 抖动时仍能去重；
 * 异常时选择放行而非拦截，避免因缓存故障导致所有消息被误杀。
 */
@Slf4j
@Service
public class DedupGuard {

    private static final String KEY_PREFIX = "bot:dedup:";

    private final StringRedisTemplate redis;

    private final ConcurrentLinkedQueue<String> localOrder = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Boolean> localSeen = new ConcurrentHashMap<>();
    private static final int LOCAL_MAX = 5000;

    public DedupGuard(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public boolean tryAcquire(String scope, String key, Duration ttl) {
        if (key == null || key.isBlank()) {
            return true;
        }
        try {

            // 用传输层唯一标识做原子占位，跨实例重试只处理一次；异常时放行优于误杀。
            Boolean first = redis.opsForValue().setIfAbsent(KEY_PREFIX + scope + ":" + key, "1", ttl);

            return !Boolean.FALSE.equals(first);
        } catch (Exception e) {
            log.warn("去重键 [{}] Redis 写入失败，退回内存窗口: {}", scope, e.getMessage());
            return localTrack(scope + ":" + key);
        }
    }

    private boolean localTrack(String k) {
        if (localSeen.putIfAbsent(k, Boolean.TRUE) != null) return false;
        localOrder.add(k);
        while (localOrder.size() > LOCAL_MAX) {
            String oldest = localOrder.poll();
            if (oldest != null) localSeen.remove(oldest);
        }
        return true;
    }
}
