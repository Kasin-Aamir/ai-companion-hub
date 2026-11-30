package com.zh.state;

import com.zh.agent.component.AffectionPolicy;
import com.zh.entity.BotState;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 用户状态的读写抽象。
 *
 * <p>数值变更统一走这里而不是直接改字段，是为了让每次改动都经过边界与策略校验，
 * 保证好感度等数值不会被写到非法区间。
 */
public interface StateManager {

    BotState getState(long userId);

    BotState getOrInitState(long userId);

    StateSnapshot snapshot(long userId);

    int applyChange(long userId, AffectionPolicy.Kind kind, int delta);

    int applyChange(long userId, AffectionPolicy.ChangeRequest req);

    int applyExtreme(long userId, String extreme);

    void updateMood(long userId, String mood);

    void updateLastTopic(long userId, String topic);

    void updateStateFromMeta(long userId, Map<String, Object> stateDelta);

    int computeFatigue(long userId, LocalDateTime now);

    long daysSinceLastActive(long userId);

    boolean bonusUsedToday(long userId);

    String getStatePrompt(long userId);

    String getStatePrompt(BotState s, long userId);
}
