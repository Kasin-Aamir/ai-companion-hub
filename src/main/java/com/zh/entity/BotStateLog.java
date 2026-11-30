package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 好感度变化流水表 bot_state_log（记忆树 WebUI 的曲线数据源）。
 * 在 RedisStateManager.applyChange CAS 成功分支异步插入；DDL 未执行时静默跳过不炸。
 */
@Data
@TableName("bot_state_log")
public class BotStateLog implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 变更后好感度（0-10000） */
    private Integer affection;
    /** 本次增量（new-old） */
    private Integer delta;
    /** 变更通道（AffectionPolicy.Kind 名，如 DAILY_PRAISE） */
    private String kind;
    private LocalDateTime createdAt;
}
