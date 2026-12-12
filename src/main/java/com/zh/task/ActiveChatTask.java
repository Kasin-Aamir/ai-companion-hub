package com.zh.task;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zh.config.QQBotProperties;
import com.zh.client.QQMessageSender;
import com.zh.entity.BotMemory;
import com.zh.entity.ChatLog;
import com.zh.entity.MemorySummary;
import com.zh.mapper.BotMemoryMapper;
import com.zh.mapper.ChatLogMapper;
import com.zh.mapper.MemorySummaryMapper;
import com.zh.agent.service.AIService;
import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 主动发起聊天的定时任务。
 *
 * <p>发起前先过闸门并参考最近聊天记录，是为了让主动消息接得上上下文，
 * 而不是每次都用同一句开场白。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ActiveChatTask {

    private final AIService aiService;
    private final QQMessageSender sender;
    private final ChatLogMapper chatLogMapper;
    private final MemorySummaryMapper memorySummaryMapper;
    private final BotMemoryMapper botMemoryMapper;
    private final StateManager stateManager;
    private final QQBotProperties bot;
    private final com.zh.agent.service.MemoryService memoryService;
    private final ProactiveGate proactiveGate;
    private final com.zh.state.HistoryStore historyStore;

    private final com.zh.handler.ReplyTagParser tagParser = new com.zh.handler.ReplyTagParser();
    private final com.zh.pet.PetPushService petPushService;
    private final Random random = new Random();

    private static final int SEND_RETRIES = 3;

    @Scheduled(cron = "0 15,45 * * * ?")
    public void randomLifeEvent() {
        if (sender.skipIfOffline("随机事件")) return;
        if (random.nextInt(100) > 20) return;

        long master = bot.getMasterQq();

        ProactiveGate.Decision pre = proactiveGate.canSend(master, "randomLifeEvent");
        if (!pre.allow()) {
            log.info("随机事件被闸门拦下（{}），本次跳过", pre.reason());
            return;
        }

        int hour = LocalTime.now().getHour();
        String timeDesc = hour < 6 ? "凌晨" : (hour < 12 ? "上午" : (hour < 18 ? "下午" : "晚上"));

        String triggerEvent = "现在是" + timeDesc + "。请你自己脑补一件你此刻正在做的离谱或日常的琐事，" +
                "比如在找东西、在吃东西、或者在和什么东西搏斗。然后给主人发一条抱怨或吐槽。";

        String msg = aiService.generateProactiveMessage(master, triggerEvent).textOrEmpty();
        if (msg == null || msg.isBlank()) {
            log.info("随机事件未生成有效回复，跳过发送");
            return;
        }

        long delaySeconds = randomDelaySeconds();
        CompletableFuture.delayedExecutor(delaySeconds, TimeUnit.SECONDS)
                .execute(() -> {

                    if (sender.skipIfOffline("随机事件延迟发送")) return;
                    // 延迟到期要再查一次闸门：这几分钟里用户可能已经说话了，不能按旧判断打扰。
                    ProactiveGate.Decision recheck = proactiveGate.canSend(master, "randomLifeEvent");
                    if (!recheck.allow()) {
                        log.info("随机事件延迟到期但闸门拦下（{}），放弃发送", recheck.reason());
                        return;
                    }
                    log.info("随机事件触发（延迟 {}s），主动发送: {}", delaySeconds, msg);
                    sendWithRetry(master, msg);
                });
    }

    private long randomDelaySeconds() {
        // 准点发消息太像定时任务：随机延后几分钟，读起来才像「刚忙完手头的事」。
        int maxMin = Math.max(0, bot.getRandomDelayMaxMinutes());
        if (maxMin == 0) {
            return 0L;
        }
        return (long) random.nextInt(maxMin + 1) * 60 + random.nextInt(60);
    }

    @Scheduled(cron = "0 0 15,21 * * ?")
    public void neglectSulkTask() {
        try {
            if (sender.skipIfOffline("冷落查岗")) return;
            long master = bot.getMasterQq();

            ProactiveGate.Decision gate = proactiveGate.canSend(master, "neglectSulk");
            if (!gate.allow()) {
                log.info("查岗被闸门拦下（{}），本次跳过", gate.reason());
                return;
            }

            QueryWrapper<ChatLog> qw = new QueryWrapper<>();
            qw.eq("user_id", master).orderByDesc("create_time").last("LIMIT 1");
            ChatLog last = chatLogMapper.selectOne(qw);
            if (last == null || last.getCreateTime() == null) return;

            long hoursSilent = java.time.Duration.between(last.getCreateTime(), LocalDateTime.now()).toHours();
            if (hoursSilent < 12) return;

            StateSnapshot state = stateManager.snapshot(master);

            int level = com.zh.agent.component.StateTranslator.levelOf(state.getAffection());
            if (level < 5) {
                log.info("已冷落 {} 小时，但关系等级 {}（{}）未到 5 级【知己】，她选择也冷处理",
                        hoursSilent, level, state.getAffection());
                return;
            }

            log.info("已被冷落 {} 小时且关系等级 {}（好感 {}），触发查岗作妖", hoursSilent, level, state.getAffection());
            String trigger = "（系统提示：主人很久没理你了，用傲娇、生气的语气查岗，质问他是不是找别的AI了。）";
            String msg = aiService.generateProactiveMessage(master, trigger).textOrEmpty();
            if (msg == null || msg.isBlank()) {
                log.warn("查岗消息生成失败，本次放弃");
                return;
            }
            sendWithRetry(master, msg);
        } catch (Exception e) {
            log.error("冷落作妖任务执行失败", e);
        }
    }

    @Scheduled(cron = "0 */30 * * * ?")
    public void memoryRecallTask() {
        if (sender.skipIfOffline("记忆回溯")) return;
        if (random.nextInt(100) >= 15) return;

        try {
            long master = bot.getMasterQq();

            ProactiveGate.Decision gate = proactiveGate.canSend(master, "memoryRecall");
            if (!gate.allow()) {
                log.info("记忆回溯被闸门拦下（{}），本次跳过", gate.reason());
                return;
            }

            QueryWrapper<BotMemory> qw = new QueryWrapper<>();
            qw.eq("user_id", master)
                    .eq("archived", BotMemory.NOT_ARCHIVED)
                    .lt("created_at", LocalDateTime.now().minusDays(1))
                    .ge("importance", 2)
                    .last("ORDER BY importance DESC, RAND() LIMIT 1");

            BotMemory memory = botMemoryMapper.selectOne(qw);
            if (memory == null || memory.getContent() == null || memory.getContent().isBlank()) {
                log.info("没有 1 天前的可用记忆，跳过回溯");
                return;
            }

            log.info("翻出旧记忆 [{}]：{}", memory.getMemType(), memory.getContent());
            String trigger = "（系统提示：你突然想起之前发生的事：\"" + memory.getContent()
                    + "\"。请以此为话题，主动找主人搭话。）";
            String msg = aiService.generateProactiveMessage(master, trigger).textOrEmpty();
            if (msg == null || msg.isBlank()) {
                log.warn("记忆回溯消息生成失败，本次放弃");
                return;
            }
            sendWithRetry(master, msg);
        } catch (Exception e) {
            log.error("记忆回溯任务执行失败", e);
        }
    }

    @Scheduled(cron = "0 0 4 * * ?")
    public void decayMemories() {
        try {
            memoryService.decayMemories();
        } catch (Exception e) {
            log.warn("记忆衰减任务异常，跳过当日: {}", e.getMessage());
        }
    }

    @Scheduled(cron = "0 0 3 * * ?")
    public void generateDiary() {
        log.info("凌晨3点，开始写昨天的日记...");

        try {
            QueryWrapper<ChatLog> query = new QueryWrapper<>();

            query.eq("user_id", bot.getMasterQq())
                    .ge("create_time", LocalDateTime.now().minusDays(1))
                    .orderByDesc("create_time")
                    .last("LIMIT 120");
            List<ChatLog> logs = chatLogMapper.selectList(query);
            if (logs != null) {
                java.util.Collections.reverse(logs);
            }

            if (logs == null || logs.isEmpty()) {
                log.info("昨天没有聊天记录，跳过日记生成");
                return;
            }

            StringBuilder sb = new StringBuilder("这是你昨天和主人的聊天记录。请以第一人称（幽幽）的视角，写一篇不超过200字的日记。\n");
            sb.append("【重点要求】：如果主人提到了他的喜好、作息、心情、或者你们约定的事情，必须在日记里详细记下来！\n");
            sb.append("以下是聊天记录：\n");

            int start = Math.max(0, logs.size() - 120);
            for (int i = start; i < logs.size() && sb.length() < 6000; i++) {
                ChatLog chatLog = logs.get(i);
                if ("[系统触发]".equals(chatLog.getContent())) {
                    continue;
                }
                sb.append(chatLog.getRole()).append(": ").append(chatLog.getContent()).append("\n");
            }

            String diaryText = com.zh.agent.component.DiaryText.clean(aiService.generateOffline(bot.getMasterQq(), sb.toString()));

            if (diaryText != null && !diaryText.isBlank()) {
                MemorySummary summary = new MemorySummary();
                summary.setUserId(bot.getMasterQq());
                summary.setSummaryText(diaryText);
                summary.setCreateTime(LocalDateTime.now());
                memorySummaryMapper.insert(summary);
                log.info("记忆已刻入 DNA：{}", diaryText);
            } else {
                log.warn("日记生成结果为空，未入库");
            }
        } catch (Exception e) {
            log.error("日记生成失败", e);
        }
    }

    private void sendWithRetry(long userId, String text) {

        if (text != null) {
            text = tagParser.parse(text).cleanText();

            text = text.replace("|", "，");
        }

        if (sender.skipIfOffline("主动消息发送")) {
            historyStore.removeLastAssistantIfMatches(
                    com.zh.state.HistoryStore.sessionKeyOf(userId, false, 0L), text);
            return;
        }

        for (int i = 0; i < SEND_RETRIES; i++) {
            if (sender.sendPrivate(userId, text)) {
                proactiveGate.recordSent(userId);

                petPushService.onProactive(userId, text);
                return;
            }
            log.warn("第 {} 次发送失败（连接不可用），1 分钟后重试", i + 1);
            try {
                TimeUnit.MINUTES.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.error("主动消息重试 {} 次仍失败，放弃: {}", SEND_RETRIES, text);

        historyStore.removeLastAssistantIfMatches(
                com.zh.state.HistoryStore.sessionKeyOf(userId, false, 0L), text);
    }
}