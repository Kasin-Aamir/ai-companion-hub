package com.zh.state;

import java.time.LocalDate;

/**
 * 节流闸门存储（解耦方案 S3）：限流/配额类 Redis Key 的唯一属主。
 * <p>
 * 收编原先散在 ProactiveGate（活跃锁、日上限、消息计数）与 MessageHandler（群聊限流）里的裸 Redis 读写，
 * 并解除 {@code msg:count} 被 ProactiveGate 写、RedisStateManager 读的隐式双属主。
 * <p>
 * Key 约定（PLAN §3.3）：
 * <ul>
 *   <li>{@code limit:group:{groupId}} —— 群聊每分钟发言配额，60s 窗口，>3 拦截</li>
 *   <li>{@code active_chat:{userId}} —— 用户刚发言过的活跃锁，TTL 300s（可配）</li>
 *   <li>{@code proactive:count:{userId}:{yyyyMMdd}} —— 当日已主动发送条数，次日 0 点过期</li>
 *   <li>{@code msg:count:{userId}:{yyyyMMdd}} —— 当日消息数（疲劳度共用），次日 0 点过期</li>
 *   <li>{@code qzone:count:{channel}:{yyyyMMdd}} —— 当日自决发表的说说/朋友圈条数（全局，PLAN §12/§13）</li>
 * </ul>
 * <p>
 * 方法刻意保持薄语义：Redis 异常直接向上抛，由调用方决定降级策略——
 * ProactiveGate 捕获后保守拦截（宁可不发），疲劳度计算捕获后返回 -1。
 * 日期取自实现内部 Clock（测试可注入）。
 */
public interface ThrottleStore {

    /** 群聊限流：60s 窗口内第 4 条起拦截 */
    int GROUP_LIMIT = 3;
    int GROUP_WINDOW_SECONDS = 60;

    /** 群聊限流计数 +1；窗口内未超限返回 true，超限返回 false */
    boolean tryAcquireGroupQuota(long groupId);

    /** 活跃锁是否存在（用户 TTL 内刚发言过） */
    boolean isActiveRecently(long userId);

    /** 写活跃锁，TTL 秒数由配置传入 */
    void markActive(long userId, long ttlSeconds);

    /** 当日已主动发送条数（无记录返回 0） */
    int proactiveCountToday(long userId);

    /** 主动消息记账 +1；当日首次写入时设置次日 0 点过期 */
    void recordProactiveSent(long userId);

    /** 当日消息数（无记录返回 0；疲劳度算式输入） */
    int messageCountToday(long userId);

    /** 当日消息数 +1；当日首次写入时设置次日 0 点过期 */
    void incrementMessageCountToday(long userId);

    /** 当日已自决发表的说说/朋友圈条数（无记录返回 0；PLAN §12/§13，channel=zone/moment） */
    int qzoneCountToday(String channel);

    /** 自决发表记账 +1；当日首次写入时设置次日 0 点过期（PLAN §12/§13，channel=zone/moment） */
    void recordQzonePosted(String channel);

    /** 计数 Key 用的日期片段（yyyyMMdd），供日志/排查 */
    static String dateSegment(LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
    }
}
