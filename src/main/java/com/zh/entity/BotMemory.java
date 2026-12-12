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

    // 1..5，参与综合分：重要度越高越压得住时间衰减。
    private Integer importance;

    private LocalDateTime createdAt;

    // 0 未归档、1 已归档：被 supersede 或权重归零后置 1，检索不再返回。
    private Integer archived;

    // 默认查询不带出这两列：只有按综合分排序的 SQL 才需要它们，
    // 其余读路径多取一列没有意义，还会把结果集撑大。
    @TableField(select = false)
    private Integer weight;

    // 最近一次被召回的时间，衰减按它算；为空时按 createdAt 起算。
    @TableField(select = false)
    private LocalDateTime lastAccessTime;
}
