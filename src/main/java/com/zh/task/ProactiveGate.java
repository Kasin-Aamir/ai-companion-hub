package com.zh.task;

import com.zh.config.QQBotProperties;
import com.zh.state.ThrottleStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * 主动消息统一闸门（P0 基础设施，PLAN §3）
 * <p>
 * 关卡顺序：① 免打扰时段 ② 活跃锁 ③ 日上限。
 * Redis 不可用时一律拦截（宁可不发）：主动消息是锦上添花，误发比不发更伤体验。
 * <br>
 * Redis Key 归 {@link ThrottleStore} 所有（S3 起唯一属主）：
 * <ul>
 *   <li>{@code active_chat:{userId}} —— 用户刚发言过的活跃锁，TTL 300s，由 MessageHandler 写入</li>
 *   <li>{@code proactive:count:{userId}:{yyyyMMdd}} —— 当日已主动发送条数，次日 0 点过期</li>
 *   <li>{@code msg:count:{userId}:{yyyyMMdd}} —— 当日消息数（疲劳度共用），次日 0 点过期</li>
 * </ul>
 * 本类只保留<b>判定逻辑</b>（关卡顺序、保守拦截、免打扰区间算法），不再直接持有 RedisTemplate。
 */
@Slf4j
@Component
public class ProactiveGate {

    private final ThrottleStore throttleStore;
    private final QQBotProperties bot;
    private final Clock clock;

    /** Spring 用这个构造器；多构造器必须显式 @Autowired，否则 Spring 会去找不存在的无参构造 */
    @Autowired
    public ProactiveGate(ThrottleStore throttleStore, QQBotProperties bot) {
        this(throttleStore, bot, Clock.systemDefaultZone());
    }

    /** 测试用构造器：注入可控 Clock 验证免打扰边界（PLAN §3.8） */
    ProactiveGate(ThrottleStore throttleStore, QQBotProperties bot, Clock clock) {
        this.throttleStore = throttleStore;
        this.bot = bot;
        this.clock = clock;
    }

    /**
     * 主动发送前统一判定（关卡顺序：① 免打扰 ② 活跃锁 ③ 日上限）。
     *
     * @param userId 目标用户
     * @param source 触发来源（如 randomLifeEvent / neglectSulk / memoryRecall），仅用于日志
     */
    public Decision canSend(long userId, String source) {
        try {
            // ① 免打扰时段（默认 23:00 ~ 08:00）
            int hour = LocalDateTime.now(clock).getHour();
            if (isQuietHour(hour)) {
                return new Decision(false, "免打扰时段 " + bot.getQuietStart() + "-" + bot.getQuietEnd());
            }

            // ② 活跃锁：用户 5 分钟内刚说过话，不插嘴
            if (throttleStore.isActiveRecently(userId)) {
                return new Decision(false, "用户刚发言过（活跃锁内）");
            }

            // ③ 日上限
            return dailyLimitDecision(userId);
        } catch (Exception e) {
            // Redis 不可用等任何异常：一律拦截（宁可不发）
            log.warn("🚫 [{}] 主动消息闸门异常，保守拦截 userId={}: {}", source, userId, e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    /**
     * 【定稿约定，勿当 bug 修（PLAN §3.2）】外部事件通道（/api/event 的熬夜提醒、天气突变等）
     * 本身就是深夜功能：**只过日上限**，刻意不过免打扰时段与活跃锁。
     * 独立成方法就是为了让这层差异显式可见，防止后续被当成 bug "修复"掉。
     */
    public Decision checkDailyLimitOnly(long userId, String source) {
        try {
            return dailyLimitDecision(userId);
        } catch (Exception e) {
            // 事件通道同样保守：Redis 异常时宁可不发
            log.warn("🚫 [{}] 事件通道日上限判定异常，保守拦截 userId={}: {}", source, userId, e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    /** 关卡 ③：当日主动消息条数达上限则拦截 */
    private Decision dailyLimitDecision(long userId) {
        int sent = throttleStore.proactiveCountToday(userId);
        if (sent >= bot.getProactiveDailyLimit()) {
            return new Decision(false, "已达当日上限 " + sent + "/" + bot.getProactiveDailyLimit());
        }
        return new Decision(true, "ok");
    }

    /** 实际发送成功后记账，日上限按此累计 */
    public void recordSent(long userId) {
        try {
            throttleStore.recordProactiveSent(userId);
        } catch (Exception e) {
            log.warn("📅 主动消息计数失败（不影响本次发送）: {}", e.getMessage());
        }
    }

    /**
     * 用户消息通过闸门后调用：写活跃锁（TTL 300s）+ 当日消息数 +1（疲劳度共用）。
     * P3 接入 MessageHandler，失败只记日志，绝不阻塞聊天主流程。
     */
    public void markUserActive(long userId) {
        try {
            throttleStore.markActive(userId, bot.getActiveChatTtlSeconds());
            throttleStore.incrementMessageCountToday(userId);
        } catch (Exception e) {
            log.warn("⏱️ 活跃锁/消息计数写入失败（不影响回复）: {}", e.getMessage());
        }
    }

    /** 免打扰判定：支持跨零点（start > end，如 23-8）与同日区间（start < end）两种配置 */
    private boolean isQuietHour(int hour) {
        int start = bot.getQuietStart();
        int end = bot.getQuietEnd();
        if (start == end) return false; // 起止相同视为不启用
        if (start < end) {
            return hour >= start && hour < end;
        }
        return hour >= start || hour < end; // 跨零点
    }

    /** 判定结果：reason 仅用于日志，便于排查"为什么没发" */
    public record Decision(boolean allow, String reason) {
    }
}
