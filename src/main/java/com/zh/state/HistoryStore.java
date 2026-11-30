package com.zh.state;

import java.util.List;
import java.util.Map;

/**
 * 对话历史存储（解耦方案 S2）：{@code chat:history:{p{userId}|g{groupId}}} 的唯一属主。
 * <p>
 * 收编原先散在 AIService（写/截断/语音标记）与 PromptAssembler（读最近 N 轮）里的裸 Redis 读写。
 * 消息格式：List&lt;Map&gt;，字段 role/user+assistant/system 与 content，JSON 序列化存 String，TTL 1 天。
 */
public interface HistoryStore {

    /** 历史里"这条是以语音发出的"标记（只存在于给模型看的上下文里） */
    String VOICE_HISTORY_MARK = "[语音]";

    /** 容量上限（条），超出淘汰最旧 */
    int CAPACITY = 40;
    /** TTL（天） */
    long TTL_DAYS = 1;

    /** 会话 Key：私聊 p{userId}，群聊 g{groupId} */
    static String sessionKeyOf(long userId, boolean group, long groupId) {
        return group ? "g" + groupId : "p" + userId;
    }

    /** 完整 Redis Key：chat:history:{sessionKey} */
    String key(String sessionKey);

    /** 读全量历史；key 不存在或异常返回空列表（调用方自行降级） */
    List<Map<String, String>> read(String sessionKey);

    /** 全量写回（TTL 1 天）；异常只记日志 */
    void save(String sessionKey, List<Map<String, String>> messages);

    /** 容量裁剪：>40 条从头淘汰，且保证 system 消息置顶（原 AIService.trimHistory 语义） */
    void trimToCapacity(List<Map<String, String>> messages);

    /** 追加一条 assistant（仅在历史已存在时写入）；返回是否落库 */
    boolean appendAssistant(String sessionKey, String content);

    /** 替换最后一条 assistant 内容（打断截断回写 / 自拍附加）；返回是否落库 */
    boolean overwriteLastAssistant(String sessionKey, String newContent);

    /** 最近一条 assistant 加语音标记（幂等，找不到 assistant 静默返回）；返回是否落库 */
    boolean markLastAssistantAsVoice(String sessionKey);

    /**
     * 删除最后一条 assistant（仅当内容匹配时）。
     * 用于主动消息重试全部失败后的回滚：不让“她以为自己说过了”的幽灵消息留在上下文里。
     */
    boolean removeLastAssistantIfMatches(String sessionKey, String content);

    /** 最后一条 assistant 内容等于 expected 时才替换（部分送达回写）；返回是否落库 */
    boolean overwriteLastAssistantIfMatches(String sessionKey, String expected, String newContent);

    /**
     * 读最近 N 轮给 Prompt 用：跳过 system（旧 system 已被新 system 取代）、单条截断 itemMax 字
     */
    List<Map<String, String>> readRecent(String sessionKey, int maxTurns, int itemMax);
}
