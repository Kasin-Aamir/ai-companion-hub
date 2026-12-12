package com.zh.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 用户状态对象，运行时由缓存承载。
 *
 * <p>把好感度、心情、时段等放同一对象，是为了让提示词拼装一次取全，
 * 避免多次跨存储读取。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BotState implements Serializable {

    private static final long serialVersionUID = 2L;

    // 首次聊天日期，相识天数按它算（首聊当天记 1 天，不记 0）。
    private LocalDate firstSeenAt;

    private int daysKnown;

    // 好感度 0..10000，每 1000 一级。
    private int affection;

    // 当天零点时的好感度：单日跳级限制以它为基准。
    private int dayStartAffection;

    // 当天普通增减的净累计，用于每日额度；暴击不计入这里。
    private int dailyDelta;

    // 最近一次正向暴击的日期（yyyyMMdd），用来保证一天只触发一次。
    private String bonusDate;

    // 乐观锁版本号：Redis 侧 CAS 比对的就是它，避免并发改好感度互相覆盖。
    private long rev;

    // 心情分值 0..100，越低越差，用于情绪阈值判定。
    private int moodValue;

    // 心情词，直接拼进提示词（「平静」「烦躁」这类）。
    private String moodToday;

    private LocalDate lastActiveDate;
}
