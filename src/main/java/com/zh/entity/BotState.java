package com.zh.entity;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 机器人对单个用户的状态快照（非数据库表，存于 Redis Hash: bot:state:{userId}）
 * P1 起好感度为 0-10000 万级刻度（每 1000 一档，0-10 级），Prompt 中只出现等级词不出现数字
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BotState implements Serializable {

    private static final long serialVersionUID = 2L;

    /** 初次见面日期 */
    private LocalDate firstSeenAt;

    /** 已认识天数 */
    private int daysKnown;

    /** 好感度 0-10000（P1 万级刻度；master 初始 2000 / 其他人 1000） */
    private int affection;

    /** 当天首次活跃时的好感度，R4 越级锁基准（跨天重置） */
    private int dayStartAffection;

    /** 当天日常累计变化（只记 R1 生效值，用于 R2；R3 不占用，跨天重置） */
    private int dailyDelta;

    /** 最近一次正向暴击的日期，R3 防刷标记（跨天重置） */
    private String bonusDate;

    /** CAS 乐观锁版本号，每次写入 +1 */
    private long rev;

    /** 心情值 0-100（初始 50，跨天衰减，日常好感联动） */
    private int moodValue;

    /** 今日心情词 */
    private String moodToday;

    /** 最后活跃日期（跨天检测依据） */
    private LocalDate lastActiveDate;
}
