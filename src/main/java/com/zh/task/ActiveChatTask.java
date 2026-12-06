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
 * 赛博生活：主动搭话 + 深夜写日记（长期记忆入库）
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

    /**
     * 赛博生活：每小时的 15 分、45 分掷骰子，随机触发脑补事件
     */
    @Scheduled(cron = "0 15,45 * * * ?")
    public void randomLifeEvent() {
        if (sender.skipIfOffline("随机事件")) return; // 掉线整轮跳过：不调 LLM、不发送
        if (random.nextInt(100) > 20) return; // 20% 概率触发

        long master = bot.getMasterQq();

        // P3：先过闸（免打扰/活跃锁/日上限），省一次 LLM 调用
        ProactiveGate.Decision pre = proactiveGate.canSend(master, "randomLifeEvent");
        if (!pre.allow()) {
            log.info("🎲 随机事件被闸门拦下（{}），本次跳过", pre.reason());
            return;
        }

        int hour = LocalTime.now().getHour();
        String timeDesc = hour < 6 ? "凌晨" : (hour < 12 ? "上午" : (hour < 18 ? "下午" : "晚上"));

        // 🚨 优化：去掉具体的死板例子，让大模型自己去发散，免得它天天抠键盘！
        String triggerEvent = "现在是" + timeDesc + "。请你自己脑补一件你此刻正在做的离谱或日常的琐事，" +
                "比如在找东西、在吃东西、或者在和什么东西搏斗。然后给主人发一条抱怨或吐槽。";

        String msg = aiService.generateProactiveMessage(master, triggerEvent).textOrEmpty();
        if (msg == null || msg.isBlank()) {
            log.info("🎲 随机事件未生成有效回复，跳过发送");
            return;
        }

        // P3 定稿：随机延迟 0~randomDelayMaxMinutes 分钟（默认 0-20，0 表示立即），
        // 模拟"她过了一会儿才想起来找你"
        long delaySeconds = randomDelaySeconds();
        CompletableFuture.delayedExecutor(delaySeconds, TimeUnit.SECONDS)
                .execute(() -> {
                    // P3：延迟醒来必须重新校验（期间用户可能刚说过话/进入免打扰/额度用完）
                    if (sender.skipIfOffline("随机事件延迟发送")) return;
                    ProactiveGate.Decision recheck = proactiveGate.canSend(master, "randomLifeEvent");
                    if (!recheck.allow()) {
                        log.info("🎲 随机事件延迟到期但闸门拦下（{}），放弃发送", recheck.reason());
                        return;
                    }
                    log.info("🎲 随机事件触发（延迟 {}s），主动发送: {}", delaySeconds, msg);
                    sendWithRetry(master, msg);
                });
    }

    /** 随机延迟秒数：0 ~ randomDelayMaxMinutes 分钟；配置为 0 表示立即发送 */
    private long randomDelaySeconds() {
        int maxMin = Math.max(0, bot.getRandomDelayMaxMinutes());
        if (maxMin == 0) {
            return 0L;
        }
        return (long) random.nextInt(maxMin + 1) * 60 + random.nextInt(60); // 0 ~ maxMin 分 59 秒
    }

    /**
     * 冷落作妖：每天 15:00 / 21:00 定点查岗。
     */
    @Scheduled(cron = "0 0 15,21 * * ?")
    public void neglectSulkTask() {
        try {
            if (sender.skipIfOffline("冷落查岗")) return;
            long master = bot.getMasterQq();

            // P3：查岗前先过闸（用户刚说过话/免打扰/日上限都不查，宁可不发）
            ProactiveGate.Decision gate = proactiveGate.canSend(master, "neglectSulk");
            if (!gate.allow()) {
                log.info("🧊 查岗被闸门拦下（{}），本次跳过", gate.reason());
                return;
            }

            QueryWrapper<ChatLog> qw = new QueryWrapper<>();
            qw.eq("user_id", master).orderByDesc("create_time").last("LIMIT 1");
            ChatLog last = chatLogMapper.selectOne(qw);
            if (last == null || last.getCreateTime() == null) return;

            long hoursSilent = java.time.Duration.between(last.getCreateTime(), LocalDateTime.now()).toHours();
            if (hoursSilent < 12) return;

            StateSnapshot state = stateManager.snapshot(master);
            // P1 定稿（PLAN §10-4）：改为等级判定，等级 < 5 不查岗（需培养到 5000+ 分）
            int level = com.zh.agent.component.StateTranslator.levelOf(state.getAffection());
            if (level < 5) {
                log.info("🧊 已冷落 {} 小时，但关系等级 {}（{}）未到 5 级【知己】，她选择也冷处理",
                        hoursSilent, level, state.getAffection());
                return;
            }

            log.info("🧊 已被冷落 {} 小时且关系等级 {}（好感 {}），触发查岗作妖", hoursSilent, level, state.getAffection());
            String trigger = "（系统提示：主人很久没理你了，用傲娇、生气的语气查岗，质问他是不是找别的AI了。）";
            String msg = aiService.generateProactiveMessage(master, trigger).textOrEmpty();
            if (msg == null || msg.isBlank()) {
                log.warn("🧊 查岗消息生成失败，本次放弃");
                return;
            }
            sendWithRetry(master, msg);
        } catch (Exception e) {
            log.error("冷落作妖任务执行失败", e);
        }
    }

    /**
     * 记忆回溯：每 30 分钟掷骰子，15% 概率随机翻出一条 1 天前的重要记忆。
     */
    @Scheduled(cron = "0 */30 * * * ?")
    public void memoryRecallTask() {
        if (sender.skipIfOffline("记忆回溯")) return;
        if (random.nextInt(100) >= 15) return; // 15% 概率触发

        try {
            long master = bot.getMasterQq();

            // P3：回溯前先过闸，与查岗/随机事件同一套规则
            ProactiveGate.Decision gate = proactiveGate.canSend(master, "memoryRecall");
            if (!gate.allow()) {
                log.info("🧠 记忆回溯被闸门拦下（{}），本次跳过", gate.reason());
                return;
            }

            QueryWrapper<BotMemory> qw = new QueryWrapper<>();
            qw.eq("user_id", master)
                    .eq("archived", BotMemory.NOT_ARCHIVED)
                    .lt("created_at", LocalDateTime.now().minusDays(1))
                    .ge("importance", 2)
                    .last("ORDER BY importance DESC, RAND() LIMIT 1"); // 👈 合并成一句

            BotMemory memory = botMemoryMapper.selectOne(qw);
            if (memory == null || memory.getContent() == null || memory.getContent().isBlank()) {
                log.info("🧠 没有 1 天前的可用记忆，跳过回溯");
                return;
            }

            log.info("🧠 翻出旧记忆 [{}]：{}", memory.getMemType(), memory.getContent());
            String trigger = "（系统提示：你突然想起之前发生的事：\"" + memory.getContent()
                    + "\"。请以此为话题，主动找主人搭话。）";
            String msg = aiService.generateProactiveMessage(master, trigger).textOrEmpty();
            if (msg == null || msg.isBlank()) {
                log.warn("🧠 记忆回溯消息生成失败，本次放弃");
                return;
            }
            sendWithRetry(master, msg);
        } catch (Exception e) {
            log.error("记忆回溯任务执行失败", e);
        }
    }

    /**
     * 树状记忆用进废退：每日 4:00 衰减 7 天（可配）未访问的记忆，归零归档。
     * 异常捕获后跳过当日，次日继续（PLAN §2.6）；只入库不发消息，不受任何主动消息闸门限制。
     */
    @Scheduled(cron = "0 0 4 * * ?")
    public void decayMemories() {
        try {
            memoryService.decayMemories();
        } catch (Exception e) {
            log.warn("🧠 记忆衰减任务异常，跳过当日: {}", e.getMessage());
        }
    }

    /**
     * 深夜写日记：每天凌晨 3 点总结昨天
     */
    @Scheduled(cron = "0 0 3 * * ?")
    public void generateDiary() {
        log.info("📝 凌晨3点，开始写昨天的日记...");

        try {
            QueryWrapper<ChatLog> query = new QueryWrapper<>();
            // 2026-12-02 修复：原来把 24h 全部聊天记录拉进内存再只取最后 120 条，
            // 聊天密集的日子是一次无上限大结果集。改为按时间倒序 LIMIT 120，再反转成时间正序。
            query.eq("user_id", bot.getMasterQq())
                    .ge("create_time", LocalDateTime.now().minusDays(1))
                    .orderByDesc("create_time")
                    .last("LIMIT 120");
            List<ChatLog> logs = chatLogMapper.selectList(query);
            if (logs != null) {
                java.util.Collections.reverse(logs); // 取最近 120 条后恢复时间正序，供日记按顺序读
            }

            if (logs == null || logs.isEmpty()) {
                log.info("📭 昨天没有聊天记录，跳过日记生成");
                return;
            }

            StringBuilder sb = new StringBuilder("这是你昨天和主人的聊天记录。请以第一人称（幽幽）的视角，写一篇不超过200字的日记。\n");
            sb.append("【重点要求】：如果主人提到了他的喜好、作息、心情、或者你们约定的事情，必须在日记里详细记下来！\n");
            sb.append("以下是聊天记录：\n");
            // 2026-11-16 压降：只取最后 120 条、总量封顶 6000 字（原来把 24h 全部记录塞进一次调用）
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
                log.info("✅ 记忆已刻入 DNA：{}", diaryText);
            } else {
                log.warn("⚠️ 日记生成结果为空，未入库");
            }
        } catch (Exception e) {
            log.error("日记生成失败", e);
        }
    }

    /**
     * 发送失败重试（🚨 核心修复：统一在此处清洗标签！）
     */
    private void sendWithRetry(long userId, String text) {
        // 🚨 终极清洗：统一走 ReplyTagParser 拿 cleanText，再清掉分段竖线（P0 收敛，不再手写正则）
        if (text != null) {
            text = tagParser.parse(text).cleanText();
            // 顺便把多出来的竖线 | 也清理一下，防止主动发消息时把竖线也暴露了
            text = text.replace("|", "，");
        }

        // 掉线时立即放弃（不空等 3×1min 重试），消息留在历史里等连接恢复后的下一轮
        if (sender.skipIfOffline("主动消息发送")) {
            historyStore.removeLastAssistantIfMatches(
                    com.zh.state.HistoryStore.sessionKeyOf(userId, false, 0L), text);
            return;
        }

        for (int i = 0; i < SEND_RETRIES; i++) {
            if (sender.sendPrivate(userId, text)) {
                proactiveGate.recordSent(userId); // P3：发送成功记账，日上限按此累计
                // 桌宠联动（PLAN §11）：主动消息发出 → 桌宠弹提醒；推送失败内部吞异常
                petPushService.onProactive(userId, text);
                return;
            }
            log.warn("📤 第 {} 次发送失败（连接不可用），1 分钟后重试", i + 1);
            try {
                TimeUnit.MINUTES.sleep(1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        log.error("📤 主动消息重试 {} 次仍失败，放弃: {}", SEND_RETRIES, text);
        // 发送失败但生成时已写入历史：回滚这条 assistant，避免她以为自己说过了
        historyStore.removeLastAssistantIfMatches(
                com.zh.state.HistoryStore.sessionKeyOf(userId, false, 0L), text);
    }
}