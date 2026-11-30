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

    private LocalDate firstSeenAt;

    private int daysKnown;

    private int affection;

    private int dayStartAffection;

    private int dailyDelta;

    private String bonusDate;

    private long rev;

    private int moodValue;

    private String moodToday;

    private LocalDate lastActiveDate;
}
