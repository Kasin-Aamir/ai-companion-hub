package com.zh.state.internal;

import com.zh.state.ThrottleStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;

/**
 * 节流闸门 Redis 实现（解耦方案 S3，逻辑自 ProactiveGate / MessageHandler 平移，行为零变化）。
 * 所有方法不捕获异常——降级策略是调用方的事（见接口注释）。
 */
@Service
public class RedisThrottleStore implements ThrottleStore {

    private final StringRedisTemplate redis;
    private final Clock clock;

    /** Spring 用这个构造器；多构造器必须显式 @Autowired，否则 Spring 会去找不存在的无参构造 */
    @Autowired
    public RedisThrottleStore(StringRedisTemplate redis) {
        this(redis, Clock.systemDefaultZone());
    }

    /** 测试用构造器：注入可控 Clock */
    public RedisThrottleStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @Override
    public boolean tryAcquireGroupQuota(long groupId) {
        String key = "limit:group:" + groupId;
        // 2026-11-05 原子化：INCR 与 EXPIRE 合一 Lua，杜绝"INCR 后崩溃留下无 TTL 键"导致
        // 群配额永久锁死；TTL=-1 的历史遗留键也会被自愈补上过期
        Long count = redis.execute(LUA_INCR_WITH_TTL, java.util.List.of(key), String.valueOf(GROUP_WINDOW_SECONDS));
        return count == null || count <= GROUP_LIMIT;
    }

    @Override
    public boolean isActiveRecently(long userId) {
        return Boolean.TRUE.equals(redis.hasKey("active_chat:" + userId));
    }

    @Override
    public void markActive(long userId, long ttlSeconds) {
        redis.opsForValue().set("active_chat:" + userId, "1", Duration.ofSeconds(ttlSeconds));
    }

    @Override
    public int proactiveCountToday(long userId) {
        return readCount(proactiveKey(userId));
    }

    @Override
    public void recordProactiveSent(long userId) {
        incrementWithMidnightExpiry(proactiveKey(userId));
    }

    @Override
    public int messageCountToday(long userId) {
        return readCount(msgCountKey(userId));
    }

    @Override
    public void incrementMessageCountToday(long userId) {
        incrementWithMidnightExpiry(msgCountKey(userId));
    }

    @Override
    public int qzoneCountToday(String channel) {
        return readCount(qzoneKey(channel));
    }

    @Override
    public void recordQzonePosted(String channel) {
        incrementWithMidnightExpiry(qzoneKey(channel));
    }

    /* ---------- 私有工具 ---------- */

    /**
     * 读计数（2026-12-02 加固）：键被外部写成非数字时 Integer.parseInt 会抛
     * NumberFormatException。疲劳度那边有 catch，但闸门日上限路径没兜住会把
     * 主动消息整体打成异常，这里统一按 0 处理。
     */
    private int readCount(String key) {
        String count = redis.opsForValue().get(key);
        if (count == null || count.isBlank()) {
            return 0;
        }
        try {
            return Integer.parseInt(count.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private String proactiveKey(long userId) {
        return "proactive:count:" + userId + ":" + ThrottleStore.dateSegment(LocalDate.now(clock));
    }

    private String msgCountKey(long userId) {
        return "msg:count:" + userId + ":" + ThrottleStore.dateSegment(LocalDate.now(clock));
    }

    /** 说说/朋友圈自决发表是"她"自己的行为，与具体用户无关；channel 区分说说(zone)/朋友圈(moment)，一天一个 Key */
    private String qzoneKey(String channel) {
        return "qzone:count:" + channel + ":" + ThrottleStore.dateSegment(LocalDate.now(clock));
    }

    /** 自增 +1；当日首次（返回 1）时设置次日 0 点过期（原 ProactiveGate 语义）。
     *  2026-11-05 原子化：INCR+EXPIRE 合一 Lua，中途崩溃不再留下无 TTL 键；TTL=-1 自愈。 */
    private void incrementWithMidnightExpiry(String key) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime midnight = now.toLocalDate().plusDays(1).atStartOfDay();
        long ttlSeconds = ChronoUnit.SECONDS.between(now, midnight);
        redis.execute(LUA_INCR_WITH_TTL, java.util.List.of(key), String.valueOf(Math.max(1, ttlSeconds)));
    }

    /** INCR + 首次/无 TTL 时补 EXPIRE（ARGV[1]=秒）；返回自增后的计数 */
    private static final org.springframework.data.redis.core.script.RedisScript<Long> LUA_INCR_WITH_TTL =
            org.springframework.data.redis.core.script.RedisScript.of("""
                    local c = redis.call('INCR', KEYS[1])
                    if c == 1 or redis.call('TTL', KEYS[1]) == -1 then
                      redis.call('EXPIRE', KEYS[1], ARGV[1])
                    end
                    return c
                    """, Long.class);
}
