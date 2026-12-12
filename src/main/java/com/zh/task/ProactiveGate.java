package com.zh.task;

import com.zh.config.QQBotProperties;
import com.zh.state.ThrottleStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 主动消息的统一闸门。
 *
 * <p>任一条件不满足就拦截，是因为主动消息属于增益行为：
 * 误发比漏发更伤体验，宁可少发也不要在深夜或离线时打扰。
 */
@Slf4j
@Component
public class ProactiveGate {

    private final ThrottleStore throttleStore;
    private final QQBotProperties bot;
    private final Clock clock;

    @Autowired
    public ProactiveGate(ThrottleStore throttleStore, QQBotProperties bot) {
        this(throttleStore, bot, Clock.systemDefaultZone());
    }

    ProactiveGate(ThrottleStore throttleStore, QQBotProperties bot, Clock clock) {
        this.throttleStore = throttleStore;
        this.bot = bot;
        this.clock = clock;
    }

    public Decision canSend(long userId, String source) {
        try {

            int hour = LocalDateTime.now(clock).getHour();

            // 主动消息是增益，误发比漏发更伤体验，因此任一闸门失败都保守拦截。
            if (isQuietHour(hour)) {
                return new Decision(false, "免打扰时段 " + bot.getQuietStart() + "-" + bot.getQuietEnd());
            }

            if (throttleStore.isActiveRecently(userId)) {
                // 用户刚说过话就等这轮自然结束，此时插话会变成「抢话」。
                return new Decision(false, "用户刚发言过（活跃锁内）");
            }

            return dailyLimitDecision(userId);
        } catch (Exception e) {

            log.warn("[{}] 主动消息闸门异常，保守拦截 userId={}: {}", source, userId, e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    public Decision checkDailyLimitOnly(long userId, String source) {
        try {
            return dailyLimitDecision(userId);
        } catch (Exception e) {

            log.warn("[{}] 事件通道日上限判定异常，保守拦截 userId={}: {}", source, userId, e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    private Decision dailyLimitDecision(long userId) {
        int sent = throttleStore.proactiveCountToday(userId);
        if (sent >= bot.getProactiveDailyLimit()) {
            return new Decision(false, "已达当日上限 " + sent + "/" + bot.getProactiveDailyLimit());
        }
        return new Decision(true, "ok");
    }

    public void recordSent(long userId) {
        try {
            throttleStore.recordProactiveSent(userId);
        } catch (Exception e) {
            log.warn("主动消息计数失败（不影响本次发送）: {}", e.getMessage());
        }
    }

    public void markUserActive(long userId) {
        try {
            throttleStore.markActive(userId, bot.getActiveChatTtlSeconds());
            throttleStore.incrementMessageCountToday(userId);
        } catch (Exception e) {
            log.warn("⏱ 活跃锁/消息计数写入失败（不影响回复）: {}", e.getMessage());
        }
    }

    private boolean isQuietHour(int hour) {
        int start = bot.getQuietStart();
        int end = bot.getQuietEnd();
        if (start == end) return false;
        if (start < end) {
            return hour >= start && hour < end;
        }
        return hour >= start || hour < end;
    }

    public record Decision(boolean allow, String reason) {
    }
}
