package com.zh.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 大模型在 BOT_META 中输出的单条记忆（非数据库表，落库时转换为 BotMemory）
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true) // 模型多输出字段时直接忽略，不炸解析
public class MemoryItem {
    private String type;          // event / fact_user / promise / self_flag
    private String content;
    private List<String> tags;
    private Integer importance;   // 1-5，缺失时按 3 处理
}
