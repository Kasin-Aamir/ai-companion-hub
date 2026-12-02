package com.zh.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 日程提醒表 bot_reminder（主人说"明早八点叫我起床"→ 到点主动消息） */
@Data
@TableName("bot_reminder")
public class BotReminder implements Serializable {

    private static final long serialVersionUID = 1L;

    /* status 合法值 */
    public static final String STATUS_PENDING = "PENDING";
    /** 抢占中（2026-12-02 幂等改造）：CAS 抢到 PENDING→SENDING 才允许发送，防多扫描/多实例双发 */
    public static final String STATUS_SENDING = "SENDING";
    public static final String STATUS_DONE = "DONE";
    public static final String STATUS_CANCELLED = "CANCELLED";
    /** 连续发送失败放弃阈值（防止离线时每 30s 无限重试刷爆 NapCat） */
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
