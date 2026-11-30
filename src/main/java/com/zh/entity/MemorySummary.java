package com.zh.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

/**
 * 记忆摘要，对应 memory_summary 表。
 *
 * <p>摘要用于压缩长期历史，避免把全部旧对话都塞进提示词。
 */
@Data
@TableName("memory_summary")
public class MemorySummary {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String summaryText;
    private LocalDateTime createTime;
}