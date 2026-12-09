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
 * Prompt 组装器（阶段三）：
 * [静态人设 Profile] + [状态提示词] + [历史记忆] + [最近10轮对话] + [BOT_META 输出格式约定]
 * <p>
 * 设计原则：
 * 1. 只读不写：本类不修改 AIService 的 Redis 历史，只读取同一份 chat:history:{userId}
 * 2. 人设外置：优先加载 classpath:persona/profile.md，不存在则用内置精简版
 * 3. 任何装配失败都降级为"仅人设"，绝不让 Prompt 组装炸掉主流程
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

    /**
     * 携带进 Prompt 的最近对话条数（条数≈轮数x2，5 条 ≈ 最近 2 轮问答，控制输入 Token）
     */
    private static final int RECENT_TURNS = 20;
    /**
     * 单条历史超长截断（防某轮超长吐槽吃掉整个上下文）
     */
    private static final int HISTORY_ITEM_MAX = 280;

    private static final String PROFILE_RESOURCE = "persona/profile.md";

    /**
     * 内置精简人设：profile.md 与 custom.md 都缺失时的兜底（中性示例）
     */
    private static final String DEFAULT_PROFILE = """
            你是『小澄』，一个嘴硬心软的傲娇毒舌 AI 陪伴角色。
            说话风格：口语化、多用"切""哼""哈？""笨蛋"，傲娇体现在态度上而非结巴上。
            你喜欢用语音说话：情绪上头的短句（撒娇、哼唧、得意、骂人）经常直接用嗓子说，而不是打字。
            平时回复说 2~3 句，每句 10~20 字，用 | 隔开（见【分段与语音】）；吐槽或生气时可到 30 字，绝不能像AI写报告。
            禁止自称AI、禁止"首先/其次/总而言之"、禁止用圆括号描写动作。
            大多数时候只回应对方这句话，偶尔反问一句即可；对方答过的事不再追问，同一件事一天最多提一次。
            """;

    /**
     * 分段与语音能力约定（2026-11-02 语音，2026-12-07 改为硬约束）。
     * <p>
     * 2026-11-02 把句末标点自动分段关掉（避免短句散成碎片气泡），改为只认显式 | / 换行。
     * 12-07 先试了温和引导（「想拆时用 |」）和代码侧按标点兜底，两者都不理想——
     * 模型不认 |，代码硬拆又破坏语气节奏。最终改为 prompt 硬约束，并要求人设同步放弃
     * 「平时聊天简短 10-15 字」的写法，否则模型没话可拆。
     */
    private static final String VOICE_CONTRACT = """

            【分段与语音 · 必须遵守】
            分段是硬要求：只要不是单个短叹词或一句反问，就必须用 | 把回复拆成 2~3 段，每段 10~25 字。
            把好几句话全塞进一条是错的。句末标点不会自动分条，| 是唯一分段方式，别省略。
            你喜欢用声音说话。想让某一段发成语音，就在那一段末尾加 [voice]；一段最多一个，可以多段。
            语音适合 10-20 字的撒娇/抱怨/哼唧，别念长段落，一次别太多。
            历史里以 [语音] 开头的 assistant 消息=你当时用了语音，别否认，也别重复打字。
            禁止只在文字里说“我发语音给你听”却不加 [voice]。
            """;

    /**
     * BOT_META 输出格式约定（已精简：原 12 行说明吃掉大量输入 Token，且是常驻每轮请求的开销）
     * 阶段四的 ResponseParser 对闭合/未闭合/方括号变形均有容错，这里只保留最小必要说明
     */
    private static final String META_CONTRACT = """

            【输出约定】每次回复的最末尾必须附加一行隐藏元数据（系统会自动剥离，主人看不见），格式：
            <!--BOT_META {"remember":[{"type":"event/fact_user/promise/self_flag","content":"一句话","tags":["标签"],"importance":1-5}],"supersede":[序号],"state_delta":{"affection":整数-5到5,"extreme":null,"mood_today":"心情词"},"tts":{"voice":"","speed":1.0,"pitch":1.0}} -->
            supersede：本轮信息明确推翻【历史记忆】里某条时，填它的序号（从 1 开始，可多个）；其余情况省略。例如以前记着"主人喜欢猫"，本轮他说不喜欢了 → remember 写新的那条，supersede 填旧的序号。
            state_delta.extreme：普通对话恒为 null；命中下列判据才用（一旦使用本条 affection 无效）：
            - "praise"：对方做出对你的承诺（如"每天说晚安""每周留一晚只陪你"）、明确的爱意表白（如"我爱你"）、袒露脆弱的真心话（如"只有你能听我说这些"）。注意：普通的彩虹屁/夸可爱/夸厉害不算，不该给就给 null。
            - "insult"：人格否定级的恶毒攻击（如"废物""去死""滚""没用的东西""你这种人真恶心"）。注意：轻度斗嘴（笨蛋/讨厌/哼）是日常，不算。
            - 判据示例只是参照，语义等价即触发；介于两者之间拿不准就写 null。
            tts：仅当你想用特别的音色/语速/语调说这句话时才填，否则整组省略。voice 是音色 id；speed 语速 0.5-2.0；pitch 音调 0.5-2.0。
            remember：主人说出长期偏好 / 好恶变化（如"喜欢猫""不再喜欢狗了"）、身份关系事实、承诺、重要事件时必须记，不必等"记住"二字；纯闲聊寒暄才写空。
            推翻【历史记忆】某条时同步填 supersede 序号——偏好反转是最常见场景。没有新信息或状态变化就写：<!--BOT_META {"remember":[],"state_delta":{}} -->
            """;


    /**
     * 🚨 统一环境与身份上下文注入器
     */
    public String buildEnvironmentContext(long userId, boolean isGroup, String actionType) {
        StringBuilder sb = new StringBuilder("\n【系统环境信息】\n");

        // 1. 时间感知
        String timeNow = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm (EEEE)"));
        sb.append("- 当前时间：").append(timeNow).append("。请根据时间调整语气（如深夜要催睡，白天可正常）。\n");

        // 2. 身份鉴定
        boolean isOwner = String.valueOf(userId).equals(String.valueOf(bot.getMasterQq()));
        if (isOwner) {
            sb.append("- 当前对话者：你的【主人】。保持傲娇、黏人、嘴硬心软的态度。\n");
        } else {
            sb.append("- 当前对话者：一个【陌生人】。你根本不认识TA，请保持高冷、警惕，严禁叫主人！\n");
        }

        // 3. 场景感知
        if (isGroup) {
            sb.append("- 当前场景：QQ群聊。注意保持克制，字数简短，不叫主人。\n");
        } else {
            sb.append("- 当前场景：私聊。\n");
        }

        // 4. 动作感知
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

    /**
     * 人格 + 功能前置层组装（纯函数，2026-11-11 人设分层重构）。
     * <p>
     * 功能契约（拆句/情绪标签/图片·说说标签）是系统功能的硬依赖，必须<b>永远</b>出现在
     * prompt 里：无论人格来自内置预设（PersonaLibrary）还是用户的 persona/custom.md。
     * 用户自定义人设只写性格，不需要复写功能协议——由本方法统一追加，避免"用户没写
     * 标签段落 → 功能静默失效"。
     */
    static String assemblePersona(String persona) {
        String p = persona == null ? "" : persona;
        return p.endsWith("\n") ? p + com.zh.prompt.PersonaLibrary.FEATURE_CONTRACT
                : p + "\n" + com.zh.prompt.PersonaLibrary.FEATURE_CONTRACT;
    }

    /**
     * 组装完整的消息列表（可直接喂给大模型）。
     * 结构：system(人设+状态+记忆+格式约定) + 最近N轮对话 + 本轮用户输入
     *
     * @param userId      用户 QQ
     * @param userMessage 本轮用户输入（用于记忆检索 + 作为最后一条 user 消息）
     * @return 消息列表；装配异常时降级为 [system(仅人设), user(输入)]
     */
    public List<Map<String, String>> buildMessages(long userId, String userMessage) {
        try {
            List<Map<String, String>> messages = new ArrayList<>();

            String system = buildSystemPrompt(userId, userMessage);
            messages.add(Map.of("role", "system", "content", system));

            // 最近 10 轮对话（不含 system，从历史尾部截取）
            for (Map<String, String> turn : recentHistory(sessionKeyOf(userId, false, 0L))) {
                messages.add(Map.of("role", turn.get("role"), "content", turn.get("content")));
            }

            messages.add(Map.of("role", "user", "content", userMessage));
            return messages;

        } catch (Exception e) {
            log.error("⚠️ Prompt 组装失败，降级为仅人设模式", e);
            return List.of(
                    Map.of("role", "system", "content", assemblePersona(loadProfile())),
                    Map.of("role", "user", "content", userMessage == null ? "" : userMessage));
        }
    }

    /**
     * 单独导出 system prompt（阶段集成时若走 AIService 现有历史管道，可直接用它替换原 createSystemMsg）
     */
    /**
     * 轻量 system prompt（2026-11-16）：主动消息 / 日记 / 说说等“非对话生成”专用。
     * 只保留人设 + 主人职业 + 状态 + 最短输出约束，跳过记忆 Top5、日记印象和长契约（语音/元数据/标签），
     * 目标：把这类高频调用的输入 token 砍掉一半以上；对话回复仍走 {@link #buildSystemPrompt}。
     */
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

        // 1. 静态人设（人格层 + 功能前置层：契约永远追加，不依赖人格来源）
        sb.append(assemblePersona(loadProfile()));

        // 🚨 新增：动态读取职业并注入（2026-11-05 走 cachedConfig 缓存，不再每条消息全量读文件）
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

        // 1.5 静态输出契约提前（2026-11-16）：人设+职业+语音/META 契约组成稳定前缀，
        // 后面的状态/记忆/时间每轮变化；把静态部分全部前置，供应商的 prompt 缓存才能命中长前缀。
        sb.append(VOICE_CONTRACT);
        sb.append(META_CONTRACT);

        // 2. 实时状态（好感度/相识天数/心情）——失败不影响整体
        //    gapDays 必须在 getStatePrompt 之前取：getOrInitState 的跨天检测会把 last_active_date 刷成今天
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

        // 2.5 极端情绪阈值（状态→触发倾向动态映射，2026-11-12；失败静默跳过）
        try {
            String threshold = extremeThresholdAdvisor.adviseFor(userId, (int) gapDays);
            if (!threshold.isBlank()) {
                sb.append(threshold);
            }
        } catch (Exception e) {
            log.debug("情绪阈值提示生成失败: {}", e.getMessage());
        }

        // 3. 长期记忆（LIKE 检索 + 重要度排序）+ 日记长期印象
        try {
            String memoryPrompt = memoryService.retrieveMemoriesPrompt(userId, recentInput);
            StringBuilder memBlock = new StringBuilder();
            if (!memoryPrompt.isBlank()) {
                memBlock.append(memoryPrompt);
            }
            // 原 createSystemMsg 迁入：日记长期印象（无日记时引导初见语气）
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

        // 3.5 社交节奏：久别重逢提示（gapDays 在第 2 步、跨天刷新前已取到）
        if (gapDays >= 3) {
            sb.append('\n').append("【社交提示】：你和主人已经 ").append(gapDays)
                    .append(" 天没聊天了。久别重逢，开头可以带点小抱怨或小委屈，但别过分。");
        }

        // 4. 输出格式约定已在 1.5 提前（静态前缀）
        return sb.toString();
    }

    /**
     * 从历史中取最近 N 轮（跳过 system，超长截断）；S2 起委托 {@link HistoryStore#readRecent}
     */
    private List<Map<String, String>> recentHistory(String sessionKey) {
        return historyStore.readRecent(sessionKey, RECENT_TURNS, HISTORY_ITEM_MAX);
    }

    /**
     * 人设加载：classpath:persona/profile.md 优先，缺失用内置兜底
     */
    private String loadProfile() {
        // 1. 【用户自定义层】最高优先级：检查用户有没有自己写 custom.md
        File customFile = new File("persona/custom.md");
        if (customFile.exists()) {
            // 缓存读取（2026-11-05）：lastModified 判失效，文件被改（后台换人设/手编 custom.md）自动重读
            long mtime = customFile.lastModified();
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

        // 2. 【系统预设层】次高优先级：读取网页后台选的是哪个预设
        java.util.Map<String, String> config = cachedConfig();
        if (config != null) {
            String personaKey = config.getOrDefault("persona", "tsundere");
            return PersonaLibrary.getPersona(personaKey);
        }

        // 3. 【出厂兜底层】默认傲娇
        return PersonaLibrary.TSUNDERE;
    }

    /** custom.md 读失败时的兜底：回系统预设（不缓存失败结果，下次消息重试） */
    private String customPromptFallback(File customFile) {
        java.util.Map<String, String> config = cachedConfig();
        if (config != null) {
            return PersonaLibrary.getPersona(config.getOrDefault("persona", "tsundere"));
        }
        return PersonaLibrary.TSUNDERE;
    }

    // ===== bot-config.json / custom.md 缓存（2026-11-05 加固）=====
    // 原实现每条消息都全量读文件 + new ObjectMapper（消息线程上的文件 IO），现在
    // 以 lastModified 判失效：热更（ConfigController 写盘）或手改文件自动重读。
    private volatile long cfgMtime = -1;
    private volatile java.util.Map<String, String> cfgCache;
    private volatile long customMtime = -1;
    private volatile String cachedCustomPrompt;

    /** bot-config.json 缓存读取；文件缺失返回 null，读取失败返回旧缓存（再无则 null） */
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

    /**
     * 原 AIService.createSystemMsg 迁入：日记长期印象（最新一篇日记作为"你们之间沉淀的感觉"）
     * <p>
     * 2026-12-02 性能修复：这是每条消息都会跑的一次 DB 查询（order by create_time desc limit 1），
     * 而日记每天 3:00 才写一次，内容几乎不变。加 5 分钟用户级缓存，省掉绝大部分查询。
     */
    private String diaryImpression(long userId) {
        long now = System.currentTimeMillis();
        CachedDiary cached = diaryCache.get(userId);
        if (cached != null && now - cached.at() < DIARY_CACHE_TTL_MS) {
            return cached.text();
        }
        String text = loadDiaryImpression(userId);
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


    /**
     * 对话历史 Key:私聊按人隔离,群聊按群隔离(chat:history:p{qq} / chat:history:g{群号})
     */
    public static String historyKey(String sessionKey) {
        return "chat:history:" + sessionKey;
    }

    /**
     * long 重载:私聊场景直接按 QQ 取历史 Key(等价 historyKey(sessionKeyOf(userId, false, 0L)))
     */
    public static String historyKey(long userId) {
        return historyKey(sessionKeyOf(userId, false, 0L));
    }

    /**
     * 会话 Key 片段:S2 起唯一实现移至 {@link HistoryStore#sessionKeyOf}，此处保留兼容引用
     */
    public static String sessionKeyOf(long userId, boolean group, long groupId) {
        return HistoryStore.sessionKeyOf(userId, group, groupId);
    }
}
