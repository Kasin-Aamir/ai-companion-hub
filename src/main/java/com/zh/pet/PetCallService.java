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
 * 桌宠电话（PLAN §11.6）：文字输入 + 语音回复，与 QQ 聊天共用历史/好感度/记忆。
 * <p>
 * 链路：桌宠 call_start / call_text → 走 {@link AIService#getAIReply}（scene=CALL，
 * 历史与状态照常读写）→ 清洗标签 → 推 call_reply 文本 → {@link TtsService} 合成 →
 * 推 call_voice（bot 与桌宠同机，直接传音频文件绝对路径）。
 * <p>
 * 单线程串行处理保证通话消息顺序；LLM 慢时排队而不是乱序。
 * 降级死命令：LLM 失败推兜底文案、TTS 失败只推文本，全程吞异常不影响聊天主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PetCallService {

    /** 接通开场白：让幽幽知道现在是在打电话，语气可以更随意亲密 */
    static final String CALL_START_PROMPT =
            "（系统提示：主人拨通了你的电话，现在是语音通话场景，请像接电话一样自然地打招呼，口语化、简短）";

    /** 通话中的用户消息统一加前缀：随历史(Redis 1天)与 chat_log 流水落库，
     *  之后幽幽翻历史就知道这轮对话是在电话里发生的（记得"打过电话"） */
    static final String CALL_TURN_PREFIX = "（电话中）";

    /** 通话时长不足该秒数不写记忆，防误触/秒挂产生垃圾记忆 */
    static final int MIN_CALL_SECONDS_FOR_MEMORY = 60;

    private static final String FALLBACK_REPLY = "（信号不太好，你再说一遍？）";

    private final AIService aiService;
    private final TtsService ttsService;
    private final PetPushService pushService;
    private final QQBotProperties bot;
    private final com.zh.agent.service.MemoryService memoryService;
    private final ReplyTagParser tagParser = new ReplyTagParser();

    /** 通话开始时间：挂断时算时长、写通话记忆用 */
    private final java.util.concurrent.ConcurrentHashMap<Long, Long> callStartAt =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 单线程串行：一条 LLM 回复往往要数秒，排队保序比并发抢跑更重要 */
    private final ExecutorService callExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "pet-call");
        t.setDaemon(true);
        return t;
    });

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        callExecutor.shutdownNow();
    }

    /** 桌宠拨通电话：生成接电话开场白 */
    public void startCall(long userId) {
        callStartAt.putIfAbsent(userId, System.currentTimeMillis());
        callExecutor.submit(() -> processCallTurn(userId, CALL_START_PROMPT));
    }

    /** 通话中的一句话 */
    public void handleCallText(long userId, String text) {
        if (text == null || text.isBlank()) return;
        callExecutor.submit(() -> processCallTurn(userId, CALL_TURN_PREFIX + text));
    }

    /** 挂断：超一分钟写一条长期记忆，让幽幽"记得自己接过这通电话" */
    public void endCall(long userId) {
        Long start = callStartAt.remove(userId);
        long seconds = start == null ? 0 : (System.currentTimeMillis() - start) / 1000;
        if (seconds < MIN_CALL_SECONDS_FOR_MEMORY) {
            log.info("📞 桌宠通话结束 userId={}（{}s，不足 {}s 不写记忆）", userId, seconds, MIN_CALL_SECONDS_FOR_MEMORY);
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
                log.info("📞 通话记忆{}：userId={} 时长={}s", ok ? "已写入" : "跳过", userId, seconds);
            } catch (Exception e) {
                log.warn("📞 通话记忆写入失败（不影响挂断）：{}", e.getMessage());
            }
        });
        log.info("📞 桌宠通话结束 userId={}（{}s）", userId, seconds);
    }

    private void processCallTurn(long userId, String prompt) {
        try {
            com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, prompt, false, 0L, "CALL");
            String text = (reply == null || reply.isBlank()) ? FALLBACK_REPLY : reply.text();

            // 与 QQ 链路同一套标签清洗：[voice]/情绪/搜图标签全部剥掉，情绪标签留给 TTS 语调；
            // displayText 按段换行拼接 —— cleanText 保留的 | 会显示在通话记录里、还会被 TTS 念出来
            ReplyTagParser.ReplyTags tags = tagParser.parse(text);
            String clean = tags.displayText();

            // 同步关键（2026-11-03）：先合成后推送 —— 文字和语音两个事件几乎同时到达桌宠，
            // 气泡出现即开口说话；若反过来先推文字，TTS 的 3~12s 延迟会让字幕抢跑。
            String path = ttsService.synthesize(clean, TtsParam.EMPTY, tags.emotion());
            pushService.callReply(clean);
            if (path != null) {
                pushService.callVoice(path, tags.emotion()); // 情绪标签随语音下发，桌宠表情联动
            } else {
                log.warn("📞 通话语音合成失败，本轮只发文字");
            }
        } catch (Exception e) {
            log.warn("📞 通话回合处理失败：{}", e.getMessage());
            try {
                pushService.callReply(FALLBACK_REPLY);
            } catch (Exception e2) {
                log.warn("📞 兜底回复推送也失败（桌宠可能未连接）: {}", e2.getMessage());
            }
        }
    }
}
