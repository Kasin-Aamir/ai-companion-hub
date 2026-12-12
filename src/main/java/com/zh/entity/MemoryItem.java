package com.zh.entity;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.Data;

import java.util.List;

/**
 * 模型输出的单条记忆候选。
 *
 * <p>与持久化实体分开，是为了先完成类型校验与去重再入库，
 * 避免把模型随口一说当成事实存下来。
 */
@Data
@JsonIgnoreProperties(ignoreUnknown = true)
public class MemoryItem {
    // 记忆类型，必须是 event / fact_user / promise / self_flag 之一，其它值入库前被丢弃。
    private String type;
    private String content;
    private List<String> tags;

    // 1..5，由模型给出；越界会被夹回区间，缺省按 3。
    private Integer importance;
}
