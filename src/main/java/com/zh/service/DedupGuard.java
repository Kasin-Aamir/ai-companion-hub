package com.zh.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * 幂等去重闸（2026-12-02）：统一"同一条输入只处理一次"的判定入口。
 *
 * <p>设计（对应面试题"重复消息与幂等"）：
 * <ul>
 *   <li><b>主通道</b>：Redis {@code SET NX EX}——幂等键跨重启、跨实例有效，TTL 显式声明时间语义
 *       （QQ 消息重推是网络抖动级别的短时重试，5 分钟足够；外部事件重发窗口给 10 分钟）；</li>
 *   <li><b>兜底</b>：Redis 不可用时退回 JVM 内存 FIFO 窗口（沿用旧 MessageHandler 5000 条方案），
 *       语义降级为"容量窗口"，但单实例下功能不炸（铁律②）；</li>
 *   <li><b>键规范</b>：{@code bot:dedup:{scope}:{key}}，scope 区分消息/事件等来源，部署清
 *       {@code bot:state:*} 不会误伤本前缀（去重键是短命键，随 TTL 自动消失）。</li>
 * </ul>
 *
 * <p>注意：幂等键必须是<b>传输层唯一标识</b>（message_id / event_id），不能用业务内容指纹——
 * 用户连发两句"你好"是合法行为，内容 hash 会误杀。仅当上游实在没有 id 时才允许指纹兜底
 * （见 EventController：type+SHA256(info)，带短 TTL）。
 */
@Slf4j
@Service
public class DedupGuard {

    private static final String KEY_PREFIX = "bot:dedup:";

    private final StringRedisTemplate redis;

    /** Redis 故障兜底：FIFO 容量窗口（容量上限而非时间窗，降级语义，见类注释） */
    private final ConcurrentLinkedQueue<String> localOrder = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Boolean> localSeen = new ConcurrentHashMap<>();
    private static final int LOCAL_MAX = 5000;

    public DedupGuard(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 尝试占用幂等键。
     *
     * @param scope 业务域（qq-msg / event / ...），防不同来源的键撞车
     * @param key   幂等键原文（message_id、event_id 等）
     * @param ttl   幂等窗口；应 ≥ 上游可能重推的最大间隔
     * @return true=首次出现，调用方继续处理；false=窗口内已出现过，直接丢弃
     */
    public boolean tryAcquire(String scope, String key, Duration ttl) {
        if (key == null || key.isBlank()) {
            return true; // 无键不拦：QQ 消息实际必带 message_id，这里只是防御
        }
        try {
            Boolean first = redis.opsForValue().setIfAbsent(KEY_PREFIX + scope + ":" + key, "1", ttl);
            // false=键已存在（重复）；null/true=视为首次（null 属于异常路径，宁可放行不误杀）
            return !Boolean.FALSE.equals(first);
        } catch (Exception e) {
            log.warn("🔐 去重键 [{}] Redis 写入失败，退回内存窗口: {}", scope, e.getMessage());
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
