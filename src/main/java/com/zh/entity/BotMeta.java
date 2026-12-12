package com.zh.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 模型回复中的结构化元数据。
 *
 * <p>与正文分离存放，是为了让「写记忆、改状态、发语音」等副作用
 * 能先被校验再执行，而不是靠解析正文里的自然语言猜测。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BotMeta {

    // 本轮要写入的新记忆；模型没提任何新事实时是空数组。
    private List<MemoryItem> remember;

    // 要作废的记忆序号（从 1 开始），对应提示词里【历史记忆】的编号。
    private List<Integer> supersede;

    @JsonProperty("state_delta")
    private StateDelta stateDelta;

    // 发声参数：整组省略表示按默认音色朗读。
    private TtsParam tts;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StateDelta {

        // 普通对话的好感度增量，范围 -5..5。
        private Integer affection;

        // 极端情绪类型（praise/insult），非空时忽略 affection，走一次性暴击。
        private String extreme;

        @JsonProperty("mood_today")
        private String moodToday;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TtsParam {

        private String voice;

        // 语速与音调，1.0 为正常，范围 0.5..2.0。
        private Double speed;

        private Double pitch;
    }
}
