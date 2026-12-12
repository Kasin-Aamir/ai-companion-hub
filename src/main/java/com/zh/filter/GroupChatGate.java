package com.zh.filter;

import com.zh.dto.ChatSession;
import org.springframework.stereotype.Component;

/**
 * 群聊是否响应的准入策略。
 *
 * <p>抽成接口是为了让「只回 @」「只回唤醒词」等策略可以按需替换或组合，
 * 而不必把判断散落在消息处理里。
 */
public interface GroupChatGate {

    boolean shouldReply(ChatSession session, String rawMessage);

    @Component
    class KeywordGate implements GroupChatGate {

        private static final String AT_PREFIX = "[CQ:at,qq=";

        private final com.zh.config.QQBotProperties bot;

        public KeywordGate(com.zh.config.QQBotProperties bot) {
            this.bot = bot;
        }

        @Override
        public boolean shouldReply(ChatSession session, String rawMessage) {
            if (!session.isGroup()) {
                return true;
            }

            if (rawMessage.contains(AT_PREFIX)) {
                // 显式 @ 一定放行：群里只有被点名时才有资格接话，否则等于刷屏。
                return true;
            }

            for (String kw : bot.getGroupTriggerKeywords()) {
                if (kw != null && !kw.isBlank() && rawMessage.contains(kw.trim())) {
                    return true;
                }
            }

            return false;
        }
    }
}