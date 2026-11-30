package com.zh.filter;

import com.zh.dto.ChatSession;
import org.springframework.stereotype.Component;

import java.util.Random;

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
        private final Random random = new Random();

        public KeywordGate(com.zh.config.QQBotProperties bot) {
            this.bot = bot;
        }

        @Override
        public boolean shouldReply(ChatSession session, String rawMessage) {
            if (!session.isGroup()) {
                return true;
            }

            if (rawMessage.contains(AT_PREFIX)) {
                return true;
            }

            for (String kw : bot.getGroupTriggerKeywords()) {
                if (kw != null && !kw.isBlank() && rawMessage.contains(kw.trim())) {
                    return true;
                }
            }

            return random.nextInt(100) + 1 <= bot.getGroupProactiveChance();
        }
    }
}
