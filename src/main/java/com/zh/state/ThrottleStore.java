package com.zh.state;

import java.time.LocalDate;

/**
 * 限频与活跃度的存储抽象。
 *
 * <p>把「群聊配额」「今日主动次数」等计数集中定义，是为了让所有主动行为
 * 共用同一套限流口径。
 */
public interface ThrottleStore {

    int GROUP_LIMIT = 3;
    int GROUP_WINDOW_SECONDS = 60;

    boolean tryAcquireGroupQuota(long groupId);

    boolean isActiveRecently(long userId);

    void markActive(long userId, long ttlSeconds);

    int proactiveCountToday(long userId);

    void recordProactiveSent(long userId);

    int messageCountToday(long userId);

    void incrementMessageCountToday(long userId);

    int qzoneCountToday(String channel);

    void recordQzonePosted(String channel);

    static String dateSegment(LocalDate date) {
        return date.format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd"));
    }
}
