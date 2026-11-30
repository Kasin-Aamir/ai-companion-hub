package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 已解锁成就记录，对应 bot_achievement 表。
 *
 * <p>按 (userId, code) 唯一，保证同一成就不会重复解锁。
 */
@Data
@TableName("bot_achievement")
public class BotAchievement implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;

    private String code;
    private LocalDateTime unlockedAt;
}
