package com.zh.dto;

/**
 * 一次会话的上下文：标识消息来自私聊还是群聊，
 * 并携带对应场景下真正需要的 QQ 号。
 * <p>
 * 所有发送回复的链路（sendReply / 语音 / 图片）都依赖它做路由，
 * 避免"群聊消息被当成私聊发给个人"这类串频道问题。
 */
public class ChatSession {

    /** 会话类型 */
    public enum ChatType {
        /** 私聊 */
        PRIVATE,
        /** 群聊 */
        GROUP
    }

    /** 私聊 / 群聊 */
    private final ChatType chatType;
    /** 发消息人的 QQ（私聊时即接收方；群聊时用于记忆/好感度等按人维度逻辑） */
    private final long userId;
    /** 群号（仅 GROUP 时有效，私聊恒为 0） */
    private final long groupId;

    private ChatSession(ChatType chatType, long userId, long groupId) {
        this.chatType = chatType;
        this.userId = userId;
        this.groupId = groupId;
    }

    /** 构造私聊会话 */
    public static ChatSession ofPrivate(long userId) {
        return new ChatSession(ChatType.PRIVATE, userId, 0L);
    }

    /** 构造群聊会话 */
    public static ChatSession ofGroup(long groupId, long userId) {
        return new ChatSession(ChatType.GROUP, userId, groupId);
    }

    public ChatType getChatType() {
        return chatType;
    }

    public long getUserId() {
        return userId;
    }

    public long getGroupId() {
        return groupId;
    }

    /** 是否群聊 */
    public boolean isGroup() {
        return chatType == ChatType.GROUP;
    }

    /**
     * 兼容旧代码的便捷入口：老链路（主动事件等）没有群上下文，一律按私聊处理。
     */
    public static ChatSession legacyPrivate(long userId) {
        return ofPrivate(userId);
    }

    @Override
    public String toString() {
        return chatType == ChatType.GROUP
                ? "group(" + groupId + ")user(" + userId + ")"
                : "private(" + userId + ")";
    }
}
