package com.zh.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * LLM 单次调用的 token 流水（bot_token_usage）。
 * 每次 AIService.callApi 结束（成功/失败）异步插一行；表缺失时静默跳过，不影响主链路。
 */
@Data
@TableName("bot_token_usage")
public class TokenUsage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String scene;
    private String model;
    private Integer promptTokens;
    private Integer completionTokens;
    /** 其中推理链 token（completion_tokens_details.reasoning_tokens） */
    private Integer reasoningTokens;
    /** 输入中命中前缀缓存的 token（prompt_tokens_details.cached_tokens） */
    private Integer cachedTokens;
    private Integer totalTokens;
    private Integer durationMs;
    private String inputPreview;
    private Integer success;
    @TableField("error_msg")
    private String errorMessage;
    private LocalDateTime createdAt;
}
