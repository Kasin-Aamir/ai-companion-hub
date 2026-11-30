package com.zh.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.ChatLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

/**
 * 聊天记录的数据访问。
 */
@Mapper
public interface ChatLogMapper extends BaseMapper<ChatLog> {

    @Select("SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, COUNT(*) AS c "
            + "FROM chat_log WHERE user_id = #{userId} AND create_time >= DATE_SUB(CURDATE(), INTERVAL #{days} DAY) "
            + "GROUP BY d ORDER BY d")
    List<Map<String, Object>> selectDailyCounts(@Param("userId") long userId, @Param("days") int days);

    @Select("SELECT HOUR(create_time) AS h, COUNT(*) AS c "
            + "FROM chat_log WHERE user_id = #{userId} GROUP BY h ORDER BY h")
    List<Map<String, Object>> selectHourCounts(@Param("userId") long userId);

    @Select("SELECT * FROM chat_log WHERE user_id = #{userId} AND create_time >= #{start} AND create_time < #{end} "
            + "ORDER BY create_time LIMIT #{limit}")
    List<ChatLog> selectByTimeRange(@Param("userId") long userId, @Param("start") java.time.LocalDateTime start,
                                    @Param("end") java.time.LocalDateTime end, @Param("limit") int limit);

    @Select("SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, COUNT(*) AS c FROM chat_log "
            + "WHERE user_id = #{userId} AND create_time >= #{start} AND create_time < #{end} GROUP BY d")
    List<Map<String, Object>> selectDailyCountsBetween(@Param("userId") long userId,
                                                       @Param("start") java.time.LocalDateTime start,
                                                       @Param("end") java.time.LocalDateTime end);

    @Select("SELECT MIN(create_time) FROM chat_log WHERE user_id = #{userId}")
    java.time.LocalDateTime selectFirstChatTime(@Param("userId") long userId);
}