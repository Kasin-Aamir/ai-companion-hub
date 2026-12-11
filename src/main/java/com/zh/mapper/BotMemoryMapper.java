package com.zh.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.zh.entity.BotMemory;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;
import java.util.Map;

/**
 * 记忆条目的数据访问。
 */
@Mapper
public interface BotMemoryMapper extends BaseMapper<BotMemory> {

    @Update("<script>"
            + "UPDATE bot_memory SET weight = LEAST(weight + #{boost}, #{max}), last_access_time = NOW() "
            + "WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int boostWeights(@Param("ids") List<Long> ids, @Param("boost") int boost, @Param("max") int max);

    @Update("UPDATE bot_memory SET weight = GREATEST(weight - #{decay}, 0) "
            + "WHERE archived = 0 AND COALESCE(last_access_time, created_at) < DATE_SUB(NOW(), INTERVAL #{days} DAY)")
    int decayWeights(@Param("decay") int decay, @Param("days") int days);

    @Update("UPDATE bot_memory SET archived = 1 WHERE archived = 0 AND weight <= 0")
    int archiveDepleted();

    @Update("<script>"
            + "UPDATE bot_memory SET archived = 1 "
            + "WHERE user_id = #{userId} AND archived = 0 AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int archiveSuperseded(@Param("userId") long userId, @Param("ids") List<Long> ids);

    @Insert("<script>"
            + "INSERT INTO bot_memory(user_id, mem_type, content, tags, importance, created_at, archived"
            + "<if test='m.weight != null'>, weight</if>)"
            + " SELECT #{m.userId}, #{m.memType}, #{m.content}, #{m.tags}, #{m.importance}, #{m.createdAt}, #{m.archived}"
            + "<if test='m.weight != null'>, #{m.weight}</if>"
            + " FROM DUAL"
            + " WHERE NOT EXISTS (SELECT 1 FROM bot_memory"
            + " WHERE user_id = #{m.userId} AND content = #{m.content} AND archived = 0)"
            + "</script>")
    int insertIfAbsent(@Param("m") BotMemory m);

    @Update("<script>"
            + "UPDATE bot_memory SET archived = 1 WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int archiveByIds(@Param("ids") List<Long> ids);

    @Select("SELECT id, mem_type AS memType, content, tags, importance, weight, "
            + "last_access_time AS lastAccessTime, created_at AS createdAt, archived "
            + "FROM bot_memory WHERE user_id = #{userId} "
            + "ORDER BY weight DESC, created_at DESC LIMIT 500")
    List<Map<String, Object>> selectNebulaRows(@Param("userId") long userId);
}
