package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** AI 长期记忆表 bot_memory */
@Data
@TableName("bot_memory")
public class BotMemory implements Serializable {

    private static final long serialVersionUID = 1L;

    /* mem_type 合法值 */
    public static final String TYPE_EVENT = "event";
    public static final String TYPE_FACT_USER = "fact_user";
    public static final String TYPE_PROMISE = "promise";
    public static final String TYPE_SELF_FLAG = "self_flag";
    /* archived 取值 */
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

    /* ===== P2 树状长期记忆（PLAN §2.3）=====
     * select=false：不出现在生成的 SELECT 列清单里，未执行 DDL 时全部现有查询照常工作（PLAN §2.6 降级铁律）；
     * INSERT 侧默认 NOT_NULL 策略，weight 为 null 时不进 SQL 列，DDL 缺失时插入不受影响。 */
    /** 记忆权重，用进废退（0-100，召回强化 +N，衰减 -N） */
    @TableField(select = false)
    private Integer weight;

    /** 最近一次被召回强化时间（null=从未被召回，衰减兜底用 created_at） */
    @TableField(select = false)
    private LocalDateTime lastAccessTime;
}
