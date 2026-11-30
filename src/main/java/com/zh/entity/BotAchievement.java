package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 成就解锁记录表 bot_achievement（游戏化层；DDL 未执行时静默停用不炸） */
@Data
@TableName("bot_achievement")
public class BotAchievement implements Serializable {

    private static final long serialVersionUID = 1L;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    /** 成就代号（AchievementCatalog 里定义，如 first_words） */
    private String code;
    private LocalDateTime unlockedAt;
}
