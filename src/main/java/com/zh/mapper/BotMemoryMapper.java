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

@Mapper
public interface BotMemoryMapper extends BaseMapper<BotMemory> {

    /* ===== P2 树状长期记忆（PLAN §2.3）=====
     * 三条 SQL 的边界逻辑与 com.zh.agent.component.MemoryScore 的纯函数镜像，
     * 语义由 MemoryScoreTest 锁定，DB 行为由人工环境回归。 */

    /**
     * 关键词命中召回后的批量强化（一条 UPDATE，调用方异步执行）：
     * weight = LEAST(weight + boost, max)，同时刷新 last_access_time。
     * 边界镜像 MemoryScore.boosted。
     */
    @Update("<script>"
            + "UPDATE bot_memory SET weight = LEAST(weight + #{boost}, #{max}), last_access_time = NOW() "
            + "WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int boostWeights(@Param("ids") List<Long> ids, @Param("boost") int boost, @Param("max") int max);

    /**
     * 每日衰减（ActiveChatTask 每日 4:00 调用）：memoryDecayDays 天未被访问的记忆 weight - decay，
     * 兜底 0。从未被召回的用 created_at 判定闲置。边界镜像 MemoryScore.decayed。
     */
    @Update("UPDATE bot_memory SET weight = GREATEST(weight - #{decay}, 0) "
            + "WHERE archived = 0 AND COALESCE(last_access_time, created_at) < DATE_SUB(NOW(), INTERVAL #{days} DAY)")
    int decayWeights(@Param("decay") int decay, @Param("days") int days);

    /** 权重归零 → 归档（不物理删除，与 enforceCapacity 归档语义一致） */
    @Update("UPDATE bot_memory SET archived = 1 WHERE archived = 0 AND weight <= 0")
    int archiveDepleted();

    /**
     * 按 id 批量归档（2026-12-07，BOT_META.supersede）：
     * 模型判定某条旧记忆被本轮信息推翻时软删，保留痕迹不物理删除。
     * 带 user_id 条件，防止跨用户误伤（ids 来自本轮该用户的检索结果）。
     * 注意：不能叫 archiveByIds——下面容量保护已有一个同名方法，
     * MyBatis 的 statement id 是「类全名.方法名」，重载会被忽略并报 "is ignored"。
     */
    @Update("<script>"
            + "UPDATE bot_memory SET archived = 1 "
            + "WHERE user_id = #{userId} AND archived = 0 AND id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int archiveSuperseded(@Param("userId") long userId, @Param("ids") List<Long> ids);

    /**
     * 原子写入（2026-12-02 幂等改造）：INSERT ... WHERE NOT EXISTS 把"查重 + 插入"合成一步。
     * 原实现先 selectCount 再 insert，两步之间有竞态——重复消息进 4 线程消息池后可能并发
     * 走到此处，两边都查到 0 然后都插。单条 SQL 内的判断与写入对同行数据是原子的。
     * weight 列可选（P2 DDL 未执行时 weight 为 null，不进 SQL，行为与旧 insert 一致）。
     *
     * @return 1=已写入；0=同用户已有相同内容的未归档记忆，被幂等跳过
     */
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

    /**
     * 批量归档指定记忆（2026-12-02）：软容量保护用。
     * 原实现在 MemoryService.enforceCapacity 里 forEach + updateById，50 条就是 50 条单行 UPDATE，
     * 且跑在消息线程上；合并成一条 IN 更新。
     */
    @Update("<script>"
            + "UPDATE bot_memory SET archived = 1 WHERE id IN "
            + "<foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach>"
            + "</script>")
    int archiveByIds(@Param("ids") List<Long> ids);

    /**
     * WebUI 记忆星云数据源：weight / last_access_time 在实体上标了 @TableField(select=false)（P2 降级兼容），
     * MyBatis-Plus 生成列清单不含它们，必须走原生 SQL 才能取到。
     * 未执行 P2 DDL 时本查询会报 Unknown column，由调用方探测降级（与 MemoryService.weightColumnReady 同一策略）。
     */
    @Select("SELECT id, mem_type AS memType, content, tags, importance, weight, "
            + "last_access_time AS lastAccessTime, created_at AS createdAt, archived "
            + "FROM bot_memory WHERE user_id = #{userId} "
            + "ORDER BY weight DESC, created_at DESC LIMIT 500")
    List<Map<String, Object>> selectNebulaRows(@Param("userId") long userId);
}
