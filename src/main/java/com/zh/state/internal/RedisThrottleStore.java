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
 * 基于 Redis 的限频实现。
 *
 * <p>注入 Clock 而非直接取系统时间，是为了让窗口边界在测试中可被精确控制。
 */
@Service
public class RedisThrottleStore implements ThrottleStore {

    private final StringRedisTemplate redis;
    private final Clock clock;

    @Autowired
    public RedisThrottleStore(StringRedisTemplate redis) {
        this(redis, Clock.systemDefaultZone());
    }

    public RedisThrottleStore(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    @Override
    public boolean tryAcquireGroupQuota(long groupId) {
        String key = "limit:group:" + groupId;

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

    private String qzoneKey(String channel) {
        return "qzone:count:" + channel + ":" + ThrottleStore.dateSegment(LocalDate.now(clock));
    }

    private void incrementWithMidnightExpiry(String key) {
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime midnight = now.toLocalDate().plusDays(1).atStartOfDay();
        long ttlSeconds = ChronoUnit.SECONDS.between(now, midnight);
        redis.execute(LUA_INCR_WITH_TTL, java.util.List.of(key), String.valueOf(Math.max(1, ttlSeconds)));
    }

    private static final org.springframework.data.redis.core.script.RedisScript<Long> LUA_INCR_WITH_TTL =
            org.springframework.data.redis.core.script.RedisScript.of("""
                    local c = redis.call('INCR', KEYS[1])
                    if c == 1 or redis.call('TTL', KEYS[1]) == -1 then
                      redis.call('EXPIRE', KEYS[1], ARGV[1])
                    end
                    return c
                    """, Long.class);
}
