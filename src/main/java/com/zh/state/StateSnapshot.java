package com.zh.state;

import com.zh.entity.BotState;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.io.Serializable;
import java.time.LocalDate;

/**
 * 状态的只读快照。
 *
 * <p>用快照而非实时对象传给提示词拼装，是为了让一轮对话内看到的状态保持一致，
 * 不会因为中途被别的线程改写而前后矛盾。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StateSnapshot implements Serializable {

    private static final long serialVersionUID = 1L;

    private LocalDate firstSeenAt;

    private int daysKnown;

    private int affection;

    private int moodValue;

    private String moodToday;

    private LocalDate lastActiveDate;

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
