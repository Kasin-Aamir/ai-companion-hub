package com.zh.state;

import java.util.List;
import java.util.Map;

/**
 * 会话历史的存储抽象。
 *
 * <p>把键的拼装规则收在接口里，是为了让私聊与群聊的历史隔离方式只有一处定义，
 * 避免各实现写出不兼容的键格式。
 */
public interface HistoryStore {

    String VOICE_HISTORY_MARK = "[语音]";

    int CAPACITY = 40;

    long TTL_DAYS = 1;

    static String sessionKeyOf(long userId, boolean group, long groupId) {
        return group ? "g" + groupId : "p" + userId;
    }

    String key(String sessionKey);

    List<Map<String, String>> read(String sessionKey);

    void save(String sessionKey, List<Map<String, String>> messages);

    void trimToCapacity(List<Map<String, String>> messages);

    boolean appendAssistant(String sessionKey, String content);

    boolean overwriteLastAssistant(String sessionKey, String newContent);

    boolean markLastAssistantAsVoice(String sessionKey);

    boolean removeLastAssistantIfMatches(String sessionKey, String content);

    boolean overwriteLastAssistantIfMatches(String sessionKey, String expected, String newContent);

    List<Map<String, String>> readRecent(String sessionKey, int maxTurns, int itemMax);
}
