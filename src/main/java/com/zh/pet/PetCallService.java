package com.zh.pet;

import com.zh.agent.service.AIService;
import com.zh.config.QQBotProperties;
import com.zh.handler.ReplyTagParser;
import com.zh.tts.TtsParam;
import com.zh.tts.TtsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 桌宠语音通话的会话管理。
 *
 * <p>通话内容是否入库取决于时长，是为了过滤掉误触即挂的无效通话，
 * 避免往记忆里塞入无意义的碎片。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PetCallService {

    static final String CALL_START_PROMPT =
            "（系统提示：主人拨通了你的电话，现在是语音通话场景，请像接电话一样自然地打招呼，口语化、简短）";

    static final String CALL_TURN_PREFIX = "（电话中）";

    static final int MIN_CALL_SECONDS_FOR_MEMORY = 60;

    private static final String FALLBACK_REPLY = "（信号不太好，你再说一遍？）";

    private final AIService aiService;
    private final TtsService ttsService;
    private final PetPushService pushService;
    private final QQBotProperties bot;
    private final com.zh.agent.service.MemoryService memoryService;
    private final ReplyTagParser tagParser = new ReplyTagParser();

    private final java.util.concurrent.ConcurrentHashMap<Long, Long> callStartAt =
            new java.util.concurrent.ConcurrentHashMap<>();

    private final ExecutorService callExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pet-call");
        t.setDaemon(true);
        return t;
    });

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        callExecutor.shutdownNow();
    }

    public void startCall(long userId) {
        callStartAt.putIfAbsent(userId, System.currentTimeMillis());
        callExecutor.submit(() -> processCallTurn(userId, CALL_START_PROMPT));
    }

    public void handleCallText(long userId, String text) {
        if (text == null || text.isBlank()) return;
        callExecutor.submit(() -> processCallTurn(userId, CALL_TURN_PREFIX + text));
    }

    public void endCall(long userId) {
        Long start = callStartAt.remove(userId);
        long seconds = start == null ? 0 : (System.currentTimeMillis() - start) / 1000;
        if (seconds < MIN_CALL_SECONDS_FOR_MEMORY) {
            log.info("桌宠通话结束 userId={}（{}s，不足 {}s 不写记忆）", userId, seconds, MIN_CALL_SECONDS_FOR_MEMORY);
            return;
        }
        long minutes = Math.max(1, seconds / 60);
        callExecutor.submit(() -> {
            try {
                com.zh.entity.MemoryItem item = new com.zh.entity.MemoryItem();
                item.setType("event");
                item.setContent("主人用桌宠打电话来找幽幽聊天，聊了大约 " + minutes + " 分钟。");
                item.setTags(java.util.List.of("电话", "桌宠"));
                item.setImportance(2);
                boolean ok = memoryService.saveMemory(userId, item);
                log.info("通话记忆{}：userId={} 时长={}s", ok ? "已写入" : "跳过", userId, seconds);
            } catch (Exception e) {
                log.warn("通话记忆写入失败（不影响挂断）：{}", e.getMessage());
            }
        });
        log.info("桌宠通话结束 userId={}（{}s）", userId, seconds);
    }

    private void processCallTurn(long userId, String prompt) {
        try {
            com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, prompt, false, 0L, "CALL");
            String text = (reply == null || reply.isBlank()) ? FALLBACK_REPLY : reply.text();

            ReplyTagParser.ReplyTags tags = tagParser.parse(text);
            String clean = tags.displayText();

            String path = ttsService.synthesize(clean, TtsParam.EMPTY, tags.emotion());
            pushService.callReply(clean);
            if (path != null) {
                pushService.callVoice(path, tags.emotion());
            } else {
                log.warn("通话语音合成失败，本轮只发文字");
            }
        } catch (Exception e) {
            log.warn("通话回合处理失败：{}", e.getMessage());
            try {
                pushService.callReply(FALLBACK_REPLY);
            } catch (Exception e2) {
                log.warn("兜底回复推送也失败（桌宠可能未连接）: {}", e2.getMessage());
            }
        }
    }
}
