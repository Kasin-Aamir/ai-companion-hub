package com.zh.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.MemorySummary;
import org.apache.ibatis.annotations.Mapper;

/**
 * 记忆摘要的数据访问。
 */
@Mapper
public interface MemorySummaryMapper extends BaseMapper<MemorySummary> {}