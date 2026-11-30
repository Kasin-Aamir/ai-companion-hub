package com.zh.entity;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import java.time.LocalDateTime;

@Data
@TableName("memory_summary")
public class MemorySummary {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String summaryText;
    private LocalDateTime createTime;
}