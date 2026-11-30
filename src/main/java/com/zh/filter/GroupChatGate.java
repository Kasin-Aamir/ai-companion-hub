package com.zh.filter;

import com.zh.dto.ChatSession;
import org.springframework.stereotype.Component;

import java.util.Random;

/**
 * 群聊拦截:决定一条群消息是否值得消耗 LLM Token。
 * 规则:被 CQ:at 点名 → 回应;文本包含唤醒词 → 回应;
 *      其余消息按配置的随机接茬概率(groupProactiveChance)随机接茬(随机活跃度),否则忽略。
 * 私聊消息永远放行(本拦截器只在群聊分支调用)。
 */
public interface GroupChatGate {

    /** @return true = 放行(走 AI 管线);false = 忽略(不计记忆、不耗 Token) */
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
                return true; // 私聊不拦
            }
            // 1. 被 @ 点名:必回应(不做 selfQq 过滤,任务 3 接多群后再细化)
            if (rawMessage.contains(AT_PREFIX)) {
                return true;
            }
            // 2. 唤醒词:任一命中即放行
            for (String kw : bot.getGroupTriggerKeywords()) {
                if (kw != null && !kw.isBlank() && rawMessage.contains(kw.trim())) {
                    return true;
                }
            }
            // 3. 随机活跃度:在以上拦截条件都未命中的情况下,不直接忽略,
            //    掷一个 1-100 的随机数,≤ 配置概率(默认 20%)则随机接茬放行,
            //    否则维持原拦截行为(不计记忆、不耗 Token)
            return random.nextInt(100) + 1 <= bot.getGroupProactiveChance();
        }
    }
}
