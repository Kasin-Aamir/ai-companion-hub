package com.zh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.BotStateLog;
import org.apache.ibatis.annotations.Mapper;

/**
 * 状态流水的数据访问。
 */
@Mapper
public interface BotStateLogMapper extends BaseMapper<BotStateLog> {
}
