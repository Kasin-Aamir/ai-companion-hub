package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 提醒记录，对应 bot_reminder 表。
 *
 * <p>带抢占状态字段，使多实例下同一提醒只会被投递一次。
 */
@Data
@TableName("bot_reminder")
public class BotReminder implements Serializable {

    private static final long serialVersionUID = 1L;

    public static final String STATUS_PENDING = "PENDING";

    public static final String STATUS_SENDING = "SENDING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_CANCELLED = "CANCELLED";

    public static final int MAX_FAIL = 3;

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private Long userId;
    private LocalDateTime remindAt;
    private String content;
    private String status;
    private Integer failCount;
    private LocalDateTime createdAt;
    private LocalDateTime sentAt;
}
