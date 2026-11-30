package com.zh.state;

import com.zh.entity.BotState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 状态只读快照（解耦方案 S1）：对外暴露的不可变视图，替代直接持有 {@link BotState} 实体。
 * 刻意不包含 rev / dayStartAffection / dailyDelta / bonusDate 等写路径内部记账字段——
 * 读方（Prompt 组装、语音情绪、主动行为）不需要，也不该看见。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StateSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    /** 初次见面日期 */
    private LocalDate firstSeenAt;

    /** 已认识天数 */
    private int daysKnown;

    /** 好感度 0-10000 万级刻度 */
    private int affection;

    /** 心情值 0-100 */
    private int moodValue;

    /** 今日心情词 */
    private String moodToday;

    /** 最后活跃日期 */
    private LocalDate lastActiveDate;

    /** 最近话题（可空） */
    private String lastTopic;

    public static StateSnapshot from(BotState s, String lastTopic) {
        return StateSnapshot.builder()
                .firstSeenAt(s.getFirstSeenAt())
                .daysKnown(s.getDaysKnown())
                .affection(s.getAffection())
                .moodValue(s.getMoodValue())
                .moodToday(s.getMoodToday())
                .lastActiveDate(s.getLastActiveDate())
                .lastTopic(lastTopic)
                .build();
    }
}
