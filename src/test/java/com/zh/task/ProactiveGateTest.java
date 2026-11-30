package com.zh.task;

import com.zh.config.QQBotProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * ProactiveGate 单元测试（PLAN §3.8）：Mock Redis，注入可控 Clock
 * 覆盖：免打扰边界（22:59/23:00/07:59/08:00）、活跃锁、日上限（第 6 条放行、第 7 条拦截）、Redis 异常一律拦截
 */
class ProactiveGateTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private QQBotProperties props;
    private ProactiveGate gate;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        when(redisTemplate.hasKey(anyString())).thenReturn(false);

        props = new QQBotProperties(); // 默认：23-8 / 6 条 / 300s
        gate = new ProactiveGate(
                new com.zh.state.internal.RedisThrottleStore(redisTemplate, fixedClock("2026-10-31T12:00")),
                props, fixedClock("2026-10-31T12:00"));
    }

    /** @param isoTime 形如 2026-10-31T22:59（不含秒，补 :00Z） */
    private Clock fixedClock(String isoTime) {
        return Clock.fixed(Instant.parse(isoTime + ":00Z"), ZoneId.of("UTC"));
    }

    private ProactiveGate gateAt(String isoTime) {
        Clock clock = fixedClock(isoTime);
        return new ProactiveGate(new com.zh.state.internal.RedisThrottleStore(redisTemplate, clock),
                props, clock);
    }

    // ===== ① 免打扰时段边界 =====

    @Test
    @DisplayName("22:59 放行，23:00 拦截（免打扰开始）")
    void quietBoundary_start() {
        assertTrue(gateAt("2026-10-31T22:59").canSend(1L, "test").allow());
        assertFalse(gateAt("2026-10-31T23:00").canSend(1L, "test").allow());
    }

    @Test
    @DisplayName("07:59 拦截，08:00 放行（免打扰结束）")
    void quietBoundary_end() {
        assertFalse(gateAt("2026-10-31T07:59").canSend(1L, "test").allow());
        assertTrue(gateAt("2026-10-31T08:00").canSend(1L, "test").allow());
    }

    @Test
    @DisplayName("凌晨 3 点写日记时段同样免打扰；同日区间配置（start<end）也正确判定")
    void quiet_otherCases() {
        assertFalse(gateAt("2026-10-31T03:00").canSend(1L, "test").allow());

        // 同日区间 1-8 点：1 点拦截、8 点放行、12 点放行
        props.setQuietStart(1);
        assertFalse(gateAt("2026-10-31T01:00").canSend(1L, "test").allow());
        assertTrue(gateAt("2026-10-31T08:00").canSend(1L, "test").allow());
        assertTrue(gateAt("2026-10-31T12:00").canSend(1L, "test").allow());
    }

    // ===== ② 活跃锁 =====

    @Test
    @DisplayName("用户 5 分钟内发言过（活跃锁存在）→ 拦截")
    void activeLock_blocks() {
        when(redisTemplate.hasKey("active_chat:10001")).thenReturn(true);
        ProactiveGate.Decision d = gate.canSend(10001L, "randomLifeEvent");
        assertFalse(d.allow());
        assertTrue(d.reason().contains("活跃锁"));
    }

    // ===== ③ 日上限 =====

    @Test
    @DisplayName("第 6 条放行、第 7 条拦截（默认上限 6）")
    void dailyLimit_boundary() {
        when(valueOps.get("proactive:count:10001:20261031")).thenReturn("5", "6");
        assertTrue(gate.canSend(10001L, "test").allow());   // 已发 5 条 → 第 6 条放行
        ProactiveGate.Decision d = gate.canSend(10001L, "test"); // 已发 6 条 → 第 7 条拦截
        assertFalse(d.allow());
        assertTrue(d.reason().contains("上限"));
    }

    // ===== ④ checkDailyLimitOnly（事件通道：只过日上限）=====

    @Test
    @DisplayName("checkDailyLimitOnly：免打扰时段（23:00）仍放行，只过日上限")
    void dailyLimitOnly_ignoresQuietHours() {
        // 23:00 属免打扰，canSend 会拦；但事件通道只过日上限，应放行
        assertFalse(gateAt("2026-10-31T23:00").canSend(10001L, "test").allow());
        assertTrue(gateAt("2026-10-31T23:00").checkDailyLimitOnly(10001L, "event:sleep").allow());
    }

    @Test
    @DisplayName("checkDailyLimitOnly：忽略活跃锁，用户刚发言也放行")
    void dailyLimitOnly_ignoresActiveLock() {
        when(redisTemplate.hasKey("active_chat:10001")).thenReturn(true);
        assertFalse(gate.canSend(10001L, "randomLifeEvent").allow()); // 活跃锁拦 canSend
        assertTrue(gate.checkDailyLimitOnly(10001L, "event:sleep").allow()); // 事件通道无视活跃锁
    }

    @Test
    @DisplayName("checkDailyLimitOnly：第 6 条放行、第 7 条拦截，仍受日上限约束")
    void dailyLimitOnly_respectsDailyLimit() {
        when(valueOps.get("proactive:count:10001:20261031")).thenReturn("5", "6");
        assertTrue(gate.checkDailyLimitOnly(10001L, "event:sleep").allow());
        ProactiveGate.Decision d = gate.checkDailyLimitOnly(10001L, "event:sleep");
        assertFalse(d.allow());
        assertTrue(d.reason().contains("上限"));
    }

    @Test
    @DisplayName("checkDailyLimitOnly：Redis 异常同样保守拦截且不向上抛")
    void dailyLimitOnly_redisFailureBlocks() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("down"));
        ProactiveGate.Decision d = gate.checkDailyLimitOnly(10001L, "event:sleep");
        assertFalse(d.allow());
        assertNotNull(d.reason());
    }

    // ===== 降级 =====

    @Test
    @DisplayName("Redis 异常 → 一律拦截（宁可不发）且不向上抛")
    void redisFailure_blocks() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("connection refused"));
        ProactiveGate.Decision d = gate.canSend(10001L, "neglectSulk");
        assertFalse(d.allow());
        assertNotNull(d.reason());
        Mockito.verify(valueOps, never()).get(anyString());
    }

    @Test
    @DisplayName("recordSent 原子 Lua 写入（INCR+EXPIRE 合一，2026-11-05）；计数失败不影响调用方")
    void recordSent_expiryAndSwallow() {
        assertDoesNotThrow(() -> gate.recordSent(10001L));
        verify(redisTemplate).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                eq(java.util.List.of("proactive:count:10001:20261031")), any());

        when(redisTemplate.execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                anyList(), any(Object[].class))).thenThrow(new RuntimeException("down"));
        assertDoesNotThrow(() -> gate.recordSent(10001L)); // 吞异常
    }

    @Test
    @DisplayName("markUserActive：写活跃锁 TTL 300s，消息计数原子 Lua（2026-11-05）；异常吞掉不阻塞聊天")
    void markUserActive() {
        assertDoesNotThrow(() -> gate.markUserActive(10001L));
        verify(valueOps).set(eq("active_chat:10001"), eq("1"), eq(java.time.Duration.ofSeconds(300)));
        verify(redisTemplate).execute(any(org.springframework.data.redis.core.script.RedisScript.class),
                eq(java.util.List.of("msg:count:10001:20261031")), any());

        doThrow(new RuntimeException("down")).when(valueOps).set(anyString(), anyString(), any(java.time.Duration.class));
        assertDoesNotThrow(() -> gate.markUserActive(10002L)); // 失败只记日志
    }
}
