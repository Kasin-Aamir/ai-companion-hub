package com.zh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.BotReminder;
import org.apache.ibatis.annotations.Mapper;

/**
 * 提醒记录的数据访问。
 */
@Mapper
public interface BotReminderMapper extends BaseMapper<BotReminder> {
}
