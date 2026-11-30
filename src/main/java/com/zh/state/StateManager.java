package com.zh.state;

import com.zh.agent.component.AffectionPolicy;
import com.zh.entity.BotState;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 状态管理器门面（解耦方案 S1）：拟人状态（好感/心情/天数）的唯一写入口与只读出口。
 * <p>
 * 实现为 {@link RedisStateManager}；调用方只依赖本接口，不依赖 Redis 细节与实现类。
 * BotState 实体后续（S4）退回 state 包内部，对外换成 {@link StateSnapshot}。
 */
public interface StateManager {

    /** 读状态（不存在则按身份初始化），含跨天逻辑；读路径唯一入口 */
    BotState getState(long userId);

    BotState getOrInitState(long userId);

    /** 只读快照（不含 CAS 版本号等内部字段）；调用方不得用它做写操作 */
    StateSnapshot snapshot(long userId);

    /** 好感度日常通道（R1/R2 → R4 → CAS）；返回写入后的好感度，CAS 失败返回 -1 */
    int applyChange(long userId, AffectionPolicy.Kind kind, int delta);

    int applyChange(long userId, AffectionPolicy.ChangeRequest req);

    /** R3 极端通道（praise/insult 白名单外退回日常） */
    int applyExtreme(long userId, String extreme);

    void updateMood(long userId, String mood);

    void updateLastTopic(long userId, String topic);

    /** 从 BOT_META 的 state_delta 一次性应用（extreme 非空时忽略 affection），全项静默降级 */
    void updateStateFromMeta(long userId, Map<String, Object> stateDelta);

    /** 疲劳度纯算式；开关关闭或 Redis 异常返回 -1 */
    int computeFatigue(long userId, LocalDateTime now);

    /** 距上次活跃天数（只读，不触发跨天；须在 getOrInitState 前调） */
    long daysSinceLastActive(long userId);

    /** 今日正向暴击（R3 praise）额度是否已占用；读失败返回 false（不阻塞读路径） */
    boolean bonusUsedToday(long userId);

    String getStatePrompt(long userId);

    String getStatePrompt(BotState s, long userId);
}
