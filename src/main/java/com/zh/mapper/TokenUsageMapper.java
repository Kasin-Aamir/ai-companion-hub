package com.zh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.TokenUsage;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * token 流水查询。聚合走 SQL（按月/天分组在 Java 里做太慢），返回 Map 避免 record 混淆问题。
 * userId <= 0 表示不过滤用户（看全局）。
 */
@Mapper
public interface TokenUsageMapper extends BaseMapper<TokenUsage> {

    @Select("""
            SELECT COALESCE(SUM(total_tokens),0) AS total,
                   COALESCE(SUM(prompt_tokens),0) AS prompt,
                   COALESCE(SUM(completion_tokens),0) AS completion,
                   COALESCE(SUM(reasoning_tokens),0) AS reasoning,
                   COALESCE(SUM(cached_tokens),0) AS cached,
                   COUNT(*) AS calls,
                   COALESCE(AVG(duration_ms),0) AS avgMs,
                   SUM(CASE WHEN success=0 THEN 1 ELSE 0 END) AS failed
            FROM bot_token_usage
            WHERE (#{userId} <= 0 OR user_id = #{userId}) AND created_at >= #{since}
            """)
    Map<String, Object> summary(@Param("userId") long userId, @Param("since") LocalDateTime since);

    @Select("""
            SELECT DATE_FORMAT(created_at, '%Y-%m-%d') AS d,
                   SUM(total_tokens) AS tokens,
                   SUM(prompt_tokens) AS prompt,
                   SUM(completion_tokens) AS completion,
                   SUM(reasoning_tokens) AS reasoning,
                   COUNT(*) AS calls
            FROM bot_token_usage
            WHERE (#{userId} <= 0 OR user_id = #{userId}) AND created_at >= #{since}
            GROUP BY DATE_FORMAT(created_at, '%Y-%m-%d')
            ORDER BY d
            """)
    List<Map<String, Object>> daily(@Param("userId") long userId, @Param("since") LocalDateTime since);

    @Select("""
            SELECT scene AS name, SUM(total_tokens) AS tokens, COUNT(*) AS calls
            FROM bot_token_usage
            WHERE (#{userId} <= 0 OR user_id = #{userId}) AND created_at >= #{since}
            GROUP BY scene ORDER BY tokens DESC
            """)
    List<Map<String, Object>> byScene(@Param("userId") long userId, @Param("since") LocalDateTime since);

    @Select("""
            SELECT model AS name, SUM(total_tokens) AS tokens, COUNT(*) AS calls
            FROM bot_token_usage
            WHERE (#{userId} <= 0 OR user_id = #{userId}) AND created_at >= #{since}
            GROUP BY model ORDER BY tokens DESC
            """)
    List<Map<String, Object>> byModel(@Param("userId") long userId, @Param("since") LocalDateTime since);
}
