package com.zh.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Data;

import java.util.List;

/**
 * 大模型按 BOT_META 约定输出的元数据块根对象
 * 对应格式：<!--BOT_META {"remember":[...],"supersede":[1],"state_delta":{...},"tts":{...}} -->
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class BotMeta {

    /** 本轮新提取的长期记忆（可空数组） */
    private List<MemoryItem> remember;

    /**
     * 本轮要作废的历史记忆序号（2026-12-07）：
     * 1-based，对应 Prompt 里【历史记忆】列表的编号；软删（archived=1）保留痕迹，不物理删除。
     * 只在本轮信息明确推翻某条旧记忆时填（如"以前说喜欢猫，现在说不喜欢了"）。
     */
    private List<Integer> supersede;

    /** 状态增量（可空对象） */
    @JsonProperty("state_delta")
    private StateDelta stateDelta;

    /** TTS 语音参数（P5 生效，P1 先入契约：模型显式值 > 情绪预设 > 引擎默认） */
    private TtsParam tts;

    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class StateDelta {

        /** 好感度变化 -5 ~ 5（ResponseParser/Policy 内还会二次夹取） */
        private Integer affection;

        /** 极端通道："praise"=极度走心（每日限 1 次）/ "insult"=严重辱骂（不限次）；缺省走日常通道。非空时忽略 affection */
        private String extreme;

        /** 今日心情词 */
        @JsonProperty("mood_today")
        private String moodToday;
    }

    /** 语音参数：voice 白名单校验、speed/pitch 由引擎 clamp 到 [0.5, 2.0]（PLAN §1.6.1） */
    @Data
    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class TtsParam {

        /** 音色 id，如 zh-CN-XiaoxiaoNeural / 克隆 voice_id；只允许 [A-Za-z0-9_-]，长度 ≤64 */
        private String voice;

        /** 语速倍率 */
        private Double speed;

        /** 音调倍率 */
        private Double pitch;
    }
}
