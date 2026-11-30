package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 长期记忆条目，对应 bot_memory 表。
 *
 * <p>带类型与权重字段，使检索可以按类型过滤并按权重排序。
 */
@Data
@TableName("bot_memory")
public class BotMemory implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String TYPE_EVENT = "event";
    public static final String TYPE_FACT_USER = "fact_user";
    public static final String TYPE_PROMISE = "promise";
    public static final String TYPE_SELF_FLAG = "self_flag";

    public static final int NOT_ARCHIVED = 0;
    public static final int ARCHIVED = 1;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String memType;
    private String content;
    private String tags;
    private Integer importance;
    private LocalDateTime createdAt;
    private Integer archived;

    @TableField(select = false)
    private Integer weight;

    @TableField(select = false)
    private LocalDateTime lastAccessTime;
}
