package com.zh.agent.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.prompt.PersonaLibrary;
import com.zh.config.QQBotProperties;
import com.zh.entity.MemorySummary;
import com.zh.mapper.MemorySummaryMapper;
import com.zh.agent.service.MemoryService;
import com.zh.state.HistoryStore;
import com.zh.state.StateManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 提示词拼装器：把人设、状态、记忆、RAG 资料与历史组织成模型输入。
 *
 * <p>各段顺序固定且带标题，是为了让模型能区分「事实」与「对话」，
 * 也便于排查时肉眼定位是哪一段影响了输出。
 * <p>检索资料放在独立段并明确要求只作参考，避免原文被整段照抄。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PromptAssembler {

    private final QQBotProperties bot;
    private final StateManager stateManager;
    private final ExtremeThresholdAdvisor extremeThresholdAdvisor;
    private final MemoryService memoryService;
    private final MemorySummaryMapper memorySummaryMapper;
    private final HistoryStore historyStore;
    private final ObjectMapper mapper = new ObjectMapper();

    private static final int RECENT_TURNS = 20;

    private static final int HISTORY_ITEM_MAX = 280;

    private static final String PROFILE_RESOURCE = "persona/profile.md";

    private static final String DEFAULT_PROFILE = """
            你是『幽幽』，一只傲娇毒舌的看板娘AI伴侣。
            说话风格：口语化、多用"切""哼""哈？""笨蛋"，傲娇体现在态度上而非结巴上。
            你喜欢用语音说话：情绪上头的短句（撒娇、哼唧、得意、骂人）经常直接用嗓子说，而不是打字。
            平时回复说 2~3 句，每句 10~20 字，用 | 隔开（见【分段与语音】）；吐槽或生气时可到 30 字，绝不能像AI写报告。
            禁止自称AI、禁止"首先/其次/总而言之"、禁止用圆括号描写动作。
            大多数时候只回应对方这句话，偶尔反问一句即可；对方答过的事不再追问，同一件事一天最多提一次。
            """;

    private static final String VOICE_CONTRACT = """

            【分段与语音 · 必须遵守】
            分段是硬要求：只要不是单个短叹词或一句反问，就必须用 | 把回复拆成 2~3 段，每段 10~25 字。
            把好几句话全塞进一条是错的。句末标点不会自动分条，| 是唯一分段方式，别省略。
            你喜欢用声音说话。想让某一段发成语音，就在那一段末尾加 [voice]；一段最多一个，可以多段。
            语音适合 10-20 字的撒娇/抱怨/哼唧，别念长段落，一次别太多。
            历史里以 [语音] 开头的 assistant 消息=你当时用了语音，别否认，也别重复打字。
            禁止只在文字里说“我发语音给你听”却不加 [voice]。
            """;

    private static final String META_CONTRACT = """

            【输出约定】每次回复的最末尾必须附加一行隐藏元数据（系统会自动剥离，用户看不见），格式：
            <!--BOT_META {"remember":[{"type":"event/fact_user/promise/self_flag","content":"一句话","tags":["标签"],"importance":1-5}],"supersede":[序号],"state_delta":{"affection":整数-5到5,"extreme":null,"mood_today":"心情词"},"tts":{"voice":"","speed":1.0,"pitch":1.0}} -->
            supersede：本轮信息明确推翻【历史记忆】里某条时，填它的序号（从 1 开始，可多个）；其余情况省略。例如以前记着“用户喜欢猫”，本轮他说不喜欢了 → remember 写新的那条，supersede 填旧的序号。
            state_delta.extreme：普通对话恒为 null；命中下列判据才用（一旦使用本条 affection 无效）：
            - "praise"：对方做出对你的承诺（如"每天说晚安""每周留一晚只陪你"）、明确的爱意表白（如"我爱你"）、袒露脆弱的真心话（如"只有你能听我说这些"）。注意：普通的彩虹屁/夸可爱/夸厉害不算，不该给就给 null。
            - "insult"：人格否定级的恶毒攻击（如"废物""去死""滚""没用的东西""你这种人真恶心"）。注意：轻度斗嘴（笨蛋/讨厌/哼）是日常，不算。
            - 判据示例只是参照，语义等价即触发；介于两者之间拿不准就写 null。
            tts：仅当你想用特别的音色/语速/语调说这句话时才填，否则整组省略。voice 是音色 id；speed 语速 0.5-2.0；pitch 音调 0.5-2.0。
            remember：用户说出长期偏好 / 好恶变化（如“喜欢猫”“不再喜欢狗了”）、身份关系事实、承诺、重要事件时必须记，不必等“记住”二字；纯闲聊寒暄才写空。
            推翻【历史记忆】某条时同步填 supersede 序号——偏好反转是最常见场景。没有新信息或状态变化就写：<!--BOT_META {"remember":[],"state_delta":{}} -->
            """;

    public String buildEnvironmentContext(long userId, boolean isGroup, String actionType) {
        StringBuilder sb = new StringBuilder("\n【系统环境信息】\n");

        String timeNow = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE)"));
        sb.append("- 当前时间：").append(timeNow).append("。请根据时间调整语气（如深夜要催睡，白天可正常）。\n");

        boolean isOwner = String.valueOf(userId).equals(String.valueOf(bot.getMasterQq()));
        if (isOwner) {
            sb.append("- 当前对话者：你的【主人】。保持傲娇、黏人、嘴硬心软的态度。\n");
        } else {
            sb.append("- 当前对话者：一个【陌生人】。你根本不认识TA，请保持高冷、警惕，严禁叫主人！\n");
        }

        if (isGroup) {
            sb.append("- 当前场景：QQ群聊。注意保持克制，字数简短，不叫主人。\n");
        } else {
            sb.append("- 当前场景：私聊。\n");
        }

        if ("POKE".equals(actionType)) {
            sb.append("- 触发动作：对方刚刚戳了戳你的头像。请针对这个动作给出傲娇/生气/警惕的反应。\n");
        } else if ("PROACTIVE".equals(actionType)) {
            sb.append("- 触发动作：你主动找主人搭话。\n");
        } else if ("CALL".equals(actionType)) {
            sb.append("- 当前场景：主人通过桌宠给你打来了电话（不是QQ聊天）。像打电话一样口语化、简短，"
                    + "可以说说你在干什么，语气可以更亲近随意。"
                    + "每句话前必须带一个情绪标签（[happy]/[veryhappy]/[angry]/[sad]/[shy]/[confused] 之一），"
                    + "让桌宠的表情跟着你的语气变。\n");
        }

        return sb.toString();
    }

    static String assemblePersona(String persona) {
        String p = persona == null ? "" : persona;
        return p.endsWith("\n") ? p + com.zh.prompt.PersonaLibrary.FEATURE_CONTRACT
                : p + "\n" + com.zh.prompt.PersonaLibrary.FEATURE_CONTRACT;
    }

    public List<Map<String, String>> buildMessages(long userId, String userMessage) {
        try {
            List<Map<String, String>> messages = new ArrayList<>();

            String system = buildSystemPrompt(userId, userMessage);
            messages.add(Map.of("role", "system", "content", system));

            for (Map<String, String> turn : recentHistory(sessionKeyOf(userId, false, 0L))) {
                messages.add(Map.of("role", turn.get("role"), "content", turn.get("content")));
            }

            messages.add(Map.of("role", "user", "content", userMessage));
            return messages;

        } catch (Exception e) {
            // 组装失败也要给模型一份可用输入：宁可用只有人设的裸提示词，也不要让这一轮直接不回。
            log.error("Prompt 组装失败，降级为仅人设模式", e);
            return List.of(
                    Map.of("role", "system", "content", assemblePersona(loadProfile())),
                    Map.of("role", "user", "content", userMessage == null ? "" : userMessage));
        }
    }

    public String buildLiteSystemPrompt(long userId) {
        StringBuilder sb = new StringBuilder(loadProfile());
        try {
            java.util.Map<String, String> config = cachedConfig();
            if (config != null) {
                String masterJob = config.getOrDefault("masterJob", "打工人");
                sb.append("\n【主人身份】：").append(masterJob)
                        .append("。只在话题自然聊到时关心一句，别每轮都提。");
            }
        } catch (Exception ignored) {
            // 精简提示词本身就是降级路径：缺配置不该反过来把主流程拖挂。
        }
        try {
            String statePrompt = stateManager.getStatePrompt(userId);
            if (statePrompt != null && !statePrompt.isBlank()) {
                sb.append('\n').append(statePrompt);
            }
        } catch (Exception ignored) {
        }
        sb.append("\n【输出要求】口语化、简短，不要自称AI、不要用书面语；直接输出正文，不要解释。");
        return sb.toString();
    }

    public String buildSystemPrompt(long userId, String recentInput) {
        StringBuilder sb = new StringBuilder();

        // 每一段上下文都单独兜异常：职业、状态、记忆任一数据源抖动都不能让整段提示词缺失，
        // 缺一段只是少一点信息，整体失败会让对话直接退回无上下文的裸聊。
        sb.append(assemblePersona(loadProfile()));

        try {
            java.util.Map<String, String> config = cachedConfig();
            if (config != null) {
                String masterJob = config.getOrDefault("masterJob", "打工人");

                sb.append("\n【主人身份补充】：主人目前的职业/身份是【").append(masterJob).append("】。");
                sb.append("只在话题自然聊到工作时，顺带关心一句（不要每轮都提，更不要反复叮嘱吃饭、护颈椎、早睡）；同一种关心一天最多一次。");
            }
        } catch (Exception e) {
            log.warn("读取职业配置失败，使用默认通用模式");
        }

        sb.append(VOICE_CONTRACT);
        sb.append(META_CONTRACT);

        long gapDays = 0;
        try {
            gapDays = stateManager.daysSinceLastActive(userId);
        } catch (Exception e) {
            log.debug("相识天数探测失败（Redis 异常?），按当天处理: {}", e.getMessage());
        }
        try {
            String statePrompt = stateManager.getStatePrompt(userId);
            if (!statePrompt.isBlank()) {
                sb.append('\n').append(statePrompt);
            }
        } catch (Exception e) {
            log.warn("状态提示词缺失（Redis 异常?）: {}", e.getMessage());
        }

        try {
            String threshold = extremeThresholdAdvisor.adviseFor(userId, (int) gapDays);
            if (!threshold.isBlank()) {
                sb.append(threshold);
            }
        } catch (Exception e) {
            log.debug("情绪阈值提示生成失败: {}", e.getMessage());
        }

        try {
            String memoryPrompt = memoryService.retrieveMemoriesPrompt(userId, recentInput);
            StringBuilder memBlock = new StringBuilder();
            if (!memoryPrompt.isBlank()) {
                memBlock.append(memoryPrompt);
            }

            String diaryPrompt = diaryImpression(userId);
            if (!diaryPrompt.isBlank()) {
                if (memBlock.length() > 0) {
                    memBlock.append('\n');
                }
                memBlock.append(diaryPrompt);
            }
            if (memBlock.length() > 0) {
                sb.append('\n').append(memBlock);
            }
        } catch (Exception e) {
            log.warn("记忆提示词缺失（MySQL 异常?）: {}", e.getMessage());
        }

        if (gapDays >= 3) {
            sb.append('\n').append("【社交提示】：你和主人已经 ").append(gapDays)
                    .append(" 天没聊天了。久别重逢，开头可以带点小抱怨或小委屈，但别过分。");
        }

        return sb.toString();
    }

    private List<Map<String, String>> recentHistory(String sessionKey) {
        return historyStore.readRecent(sessionKey, RECENT_TURNS, HISTORY_ITEM_MAX);
    }

    private String loadProfile() {

        File customFile = new File("persona/custom.md");
        if (customFile.exists()) {

            long mtime = customFile.lastModified();
            // 人设每轮都要拼，读盘会变成热路径；按 mtime 失效既省 I/O，改完文件也能立刻生效。
            if (cachedCustomPrompt == null || mtime != customMtime) {
                try {
                    String customPrompt = new String(java.nio.file.Files.readAllBytes(customFile.toPath()), java.nio.charset.StandardCharsets.UTF_8);
                    if (!customPrompt.isBlank()) {
                        cachedCustomPrompt = customPrompt;
                        customMtime = mtime;
                        return customPrompt;
                    }
                } catch (Exception e) {
                    log.warn("读取 custom.md 失败，将使用系统预设人设");
                    return customPromptFallback(customFile);
                }
            } else {
                return cachedCustomPrompt;
            }
        } else {
            customMtime = -1;
            cachedCustomPrompt = null;
        }

        java.util.Map<String, String> config = cachedConfig();
        if (config != null) {
            String personaKey = config.getOrDefault("persona", "tsundere");
            return PersonaLibrary.getPersona(personaKey);
        }

        return PersonaLibrary.TSUNDERE;
    }

    private String customPromptFallback(File customFile) {
        java.util.Map<String, String> config = cachedConfig();
        if (config != null) {
            return PersonaLibrary.getPersona(config.getOrDefault("persona", "tsundere"));
        }
        return PersonaLibrary.TSUNDERE;
    }

    private volatile long cfgMtime = -1;
    private volatile java.util.Map<String, String> cfgCache;
    private volatile long customMtime = -1;
    private volatile String cachedCustomPrompt;

    @SuppressWarnings("unchecked")
    private java.util.Map<String, String> cachedConfig() {
        File configFile = new File("bot-config.json");
        if (!configFile.exists()) {
            cfgMtime = -1;
            cfgCache = null;
            return null;
        }
        long mtime = configFile.lastModified();
        java.util.Map<String, String> cache = cfgCache;
        // 配置支持热更，按 mtime 判断是否重读；读失败时沿用旧缓存，
        // 宁可继续用上一份配置，也不能因为一次坏文件把整轮对话打回裸聊。
        if (cache == null || mtime != cfgMtime) {
            try {
                cache = mapper.readValue(configFile, java.util.Map.class);
                cfgCache = cache;
                cfgMtime = mtime;
            } catch (Exception e) {
                log.warn("读取配置失败（沿用旧缓存）: {}", e.getMessage());
            }
        }
        return cache;
    }

    private String diaryImpression(long userId) {
        long now = System.currentTimeMillis();
        CachedDiary cached = diaryCache.get(userId);
        if (cached != null && now - cached.at() < DIARY_CACHE_TTL_MS) {
            return cached.text();
        }
        String text = loadDiaryImpression(userId);
        // 只做粗暴上限保护：条目破两千说明用户量级已超预期，整表清空的代价远小于内存失控。
        if (diaryCache.size() > 2_000) {
            diaryCache.clear();
        }
        diaryCache.put(userId, new CachedDiary(text, now));
        return text;
    }

    private record CachedDiary(String text, long at) {
    }

    private static final long DIARY_CACHE_TTL_MS = 5 * 60_000L;
    private final java.util.Map<Long, CachedDiary> diaryCache = new java.util.concurrent.ConcurrentHashMap<>();

    private String loadDiaryImpression(long userId) {
        try {
            com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<MemorySummary> query =
                    new com.baomidou.mybatisplus.core.conditions.query.QueryWrapper<>();
            query.eq("user_id", userId).orderByDesc("create_time").last("LIMIT 1");
            MemorySummary memory = memorySummaryMapper.selectOne(query);
            if (memory == null || memory.getSummaryText() == null || memory.getSummaryText().isBlank()) {
                return "【你们的关系】：你们刚认识不久，你对主人还带着点新鲜的戒备和好奇。";
            }
            return "【你们之间沉淀的感觉】（来自你最近一篇日记）："
                    + com.zh.agent.component.DiaryText.clean(memory.getSummaryText());
        } catch (Exception e) {
            log.warn("日记印象读取失败: {}", e.getMessage());
            return "";
        }
    }

    public static String historyKey(String sessionKey) {
        return "chat:history:" + sessionKey;
    }

    public static String historyKey(long userId) {
        return historyKey(sessionKeyOf(userId, false, 0L));
    }

    public static String sessionKeyOf(long userId, boolean group, long groupId) {
        return HistoryStore.sessionKeyOf(userId, group, groupId);
    }
}
