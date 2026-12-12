package com.zh.dto;

/**
 * 一次会话的标识。
 *
 * <p>把「私聊/群聊 + 用户 + 群号」打包成一个值对象，是为了让下层不必到处传三个参数，
 * 也避免群号与用户号在调用链上被写反。
 */
public class ChatSession {

    public enum ChatType {

        PRIVATE,

        GROUP
    }

    private final ChatType chatType;

    private final long userId;

    // 私聊固定为 0：所有下游都用「groupId 是否为 0」兼容旧调用。
    private final long groupId;

    private ChatSession(ChatType chatType, long userId, long groupId) {
        this.chatType = chatType;
        this.userId = userId;
        this.groupId = groupId;
    }

    public static ChatSession ofPrivate(long userId) {
        return new ChatSession(ChatType.PRIVATE, userId, 0L);
    }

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

    public boolean isGroup() {
        return chatType == ChatType.GROUP;
    }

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
