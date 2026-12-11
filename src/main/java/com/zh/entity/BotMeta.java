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

    private List<MemoryItem> remember;

    private List<Integer> supersede;

    @JsonProperty("state_delta")
    private StateDelta stateDelta;

    private TtsParam tts;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StateDelta {

        private Integer affection;

        private String extreme;

        @JsonProperty("mood_today")
        private String moodToday;
    }

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TtsParam {

        private String voice;

        private Double speed;

        private Double pitch;
    }
}
