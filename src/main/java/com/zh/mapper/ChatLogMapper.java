package com.zh.mapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.ChatLog;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface ChatLogMapper extends BaseMapper<ChatLog> {

    /** 按天消息量（仪表盘近 N 天趋势）：d 为 yyyy-MM-dd 字符串 */
    @Select("SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, COUNT(*) AS c "
            + "FROM chat_log WHERE user_id = #{userId} AND create_time >= DATE_SUB(CURDATE(), INTERVAL #{days} DAY) "
            + "GROUP BY d ORDER BY d")
    List<Map<String, Object>> selectDailyCounts(@Param("userId") long userId, @Param("days") int days);

    /** 按小时消息量（仪表盘活跃时段分布）：h 为 0-23 */
    @Select("SELECT HOUR(create_time) AS h, COUNT(*) AS c "
            + "FROM chat_log WHERE user_id = #{userId} GROUP BY h ORDER BY h")
    List<Map<String, Object>> selectHourCounts(@Param("userId") long userId);

    /**
     * 回忆杀（§16）：某时刻区间内的历史消息（左闭右开，索引友好）。
     * <p>注意：MyBatis 的 statement id 只取「接口名.方法名」，同名重载会互相覆盖并刷启动 ERROR，
     * 故本方法不可再加同参不同个数的重载；需要不同上限时由调用方传 limit。
     */
    @Select("SELECT * FROM chat_log WHERE user_id = #{userId} AND create_time >= #{start} AND create_time < #{end} "
            + "ORDER BY create_time LIMIT #{limit}")
    List<ChatLog> selectByTimeRange(@Param("userId") long userId, @Param("start") java.time.LocalDateTime start,
                                    @Param("end") java.time.LocalDateTime end, @Param("limit") int limit);

    /** 回忆杀（§16）：区间内按天消息量（d 为 yyyy-MM-dd），用于「N 天前就近回退」选日 */
    @Select("SELECT DATE_FORMAT(create_time, '%Y-%m-%d') AS d, COUNT(*) AS c FROM chat_log "
            + "WHERE user_id = #{userId} AND create_time >= #{start} AND create_time < #{end} GROUP BY d")
    List<Map<String, Object>> selectDailyCountsBetween(@Param("userId") long userId,
                                                       @Param("start") java.time.LocalDateTime start,
                                                       @Param("end") java.time.LocalDateTime end);

    /** 回忆杀（§16）：与某用户的第一次聊天时间（无记录返回 null） */
    @Select("SELECT MIN(create_time) FROM chat_log WHERE user_id = #{userId}")
    java.time.LocalDateTime selectFirstChatTime(@Param("userId") long userId);
}