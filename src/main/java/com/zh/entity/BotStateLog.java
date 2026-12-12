package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 状态变更流水，对应 bot_state_log 表。
 *
 * <p>记录每次增减与原因，使好感度变化可回溯，便于排查异常波动。
 */
@Data
@TableName("bot_state_log")
public class BotStateLog implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;

    // 变更后的好感度，用于回放「第 N 次变更后变成多少」。
    private Integer affection;

    // 本次变化量，带符号；与 affection 一起就能还原出变更前。
    private Integer delta;

    // 变更类型（normal/extreme_praise/extreme_insult），排查异常波动时按它筛。
    private String kind;
    private LocalDateTime createdAt;
}
