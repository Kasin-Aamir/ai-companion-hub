package com.zh.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 模型用量流水，对应 bot_token_usage 表。
 *
 * <p>同时记录场景与模型名，使成本可以按功能拆分统计。
 */
@Data
@TableName("bot_token_usage")
public class TokenUsage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    // 调用场景（CHAT/SUMMARY/COMMENT 等），按场景统计消耗用。
    private String scene;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;

    // 推理模型单独计费的思维链 token，普通模型为 0。
    private Integer reasoningTokens;

    // 命中上下文缓存、按折扣计价的 token 数。
    private Integer cachedTokens;
    private Integer totalTokens;

    // 单次调用耗时（毫秒），用于定位慢请求。
    private Integer durationMs;
    // 用户输入摘要，只留前 200 字，便于回溯是哪个问题烧的钱。
    private String inputPreview;
    private Integer success;
    @TableField("error_msg")
    private String errorMessage;
    private LocalDateTime createdAt;
}
