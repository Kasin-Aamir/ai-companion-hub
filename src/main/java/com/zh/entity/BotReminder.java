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

    // 计划提醒时间，调度按它轮询。
    private LocalDateTime remindAt;

    private String content;

    // PENDING → SENDING → DONE 的抢占状态机：先占位再发送，多实例下同一条只会发一次。
    private String status;

    // 投递失败次数，到 MAX_FAIL 置 DONE 不再重试，避免无限循环骚扰。
    private Integer failCount;

    private LocalDateTime createdAt;

    // 实际送达时间，用于排查「到点没收到」。
    private LocalDateTime sentAt;
}
