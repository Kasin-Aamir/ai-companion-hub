package com.zh.handler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.dto.ChatSession;
import com.zh.config.QQBotProperties;
import com.zh.client.QQMessageSender;
import com.zh.strategy.BaiduSearcher;
import com.zh.strategy.ImageSearcher;
import com.zh.agent.service.AIService;
import com.zh.filter.GroupChatGate;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.springframework.stereotype.Component;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class MessageHandler {

    private final AIService aiService;
    private final QQBotProperties bot;
    private final QQMessageSender sender;
    private final GroupChatGate groupChatGate;
    private final com.zh.state.ThrottleStore throttleStore;
    private final com.zh.state.HistoryStore historyStore;
    private final com.zh.task.ProactiveGate proactiveGate;
    private final com.zh.state.StateManager stateManager;
    private final com.zh.pet.PetPushService petPushService;
    private final com.zh.qzone.QzonePoster qzonePoster;
    private final com.zh.qzone.QzoneGate qzoneGate;
    private final com.zh.qzone.QzoneAwareness qzoneAwareness;
    private final com.zh.wechat.MomentPoster momentPoster;
    private final com.zh.image.ImageGenClient imageGenClient;
    private final com.zh.task.ReminderService reminderService;
    private final com.zh.service.ImageGalleryService galleryService;
    private final com.zh.task.GamificationService gamificationService;
    private final com.zh.service.WordCloudService wordCloudService;
    private final com.zh.task.FlashbackService flashbackService;
    private final com.zh.agent.service.BlogApiClient blogApiClient;
    private final com.zh.agent.service.WishApiClient wishApiClient;
    private final ReplyTagParser tagParser = new ReplyTagParser();
    private final ObjectMapper mapper = new ObjectMapper();
    private final Random random = new Random();

    /**
     * 媒体类外呼（TTS / 图片下载 / 生图）统一线程池。
     * <b>单线程是有意为之</b>：ComfyUI 与 GPT-SoVITS 共用 6G 显存，并行会触发 native 崩溃
     * （见 MediaExecutorConfig 注释）。这里只负责把重活挪出消息线程池，不承诺并发。
     */
    private final ExecutorService mediaExecutor;


    // 🚨 新增：专门用来发网络请求的客户端
    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    private final ConcurrentHashMap<Long, Long> userVersions = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> seenMessageOrder = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Boolean> seenMessageIds = new ConcurrentHashMap<>();
    private static final int MAX_TRACKED_MESSAGES = 5000;
    /** 消息处理线程数（LLM 调用是阻塞的，4 条并发已能压满单实例的 API 配额） */
    private static final int MSG_WORKER_THREADS = 4;
    /**
     * 消息排队上限（2026-12-02 修复）：原来用 {@code Executors.newFixedThreadPool}，
     * 内部是<b>无界</b> LinkedBlockingQueue。LLM 慢响应/断线重连消息洪峰时任务无限堆积，
     * 表现为延迟越来越长 + 堆内存只涨不降，最后 OOM。改为有界队列 + 显式丢弃。
     */
    private static final int MSG_QUEUE_CAPACITY = 200;
    private static final java.util.concurrent.atomic.AtomicInteger MSG_WORKER_SEQ = new java.util.concurrent.atomic.AtomicInteger();
    private final ExecutorService executor = new java.util.concurrent.ThreadPoolExecutor(
            MSG_WORKER_THREADS, MSG_WORKER_THREADS, 0L, TimeUnit.MILLISECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>(MSG_QUEUE_CAPACITY),
            r -> {
                Thread t = new Thread(r, "msg-worker-" + MSG_WORKER_SEQ.incrementAndGet());
                t.setDaemon(true);
                return t;
            },
            new java.util.concurrent.ThreadPoolExecutor.AbortPolicy());
    private static final String[] DEFAULT_REPLIES = {"嗯？", "咋啦？", "在呢，干嘛？"};
    private static final long POKE_COOLDOWN_MS = 10_000;
    /** 网络图片下载上限（2026-12-02：与 AIService.MAX_IMAGE_BYTES 同口径） */
    private static final long MAX_DOWNLOAD_IMAGE_BYTES = 5L * 1024 * 1024;
    private final ConcurrentHashMap<Long, Long> lastPokeAt = new ConcurrentHashMap<>();
    // 趣味小指令（§15）："今天吃什么"重摇记账 [epochDay, attempt]，按人一条、跨天自动归零
    private final ConcurrentHashMap<Long, long[]> foodPickState = new ConcurrentHashMap<>();

    public MessageHandler(AIService aiService, QQBotProperties bot, QQMessageSender sender,
                          GroupChatGate groupChatGate, com.zh.state.ThrottleStore throttleStore,
                          com.zh.state.HistoryStore historyStore,
                          com.zh.task.ProactiveGate proactiveGate,
                          com.zh.state.StateManager stateManager,
                          com.zh.pet.PetPushService petPushService,
                          com.zh.qzone.QzonePoster qzonePoster,
                          com.zh.qzone.QzoneGate qzoneGate,
                          com.zh.qzone.QzoneAwareness qzoneAwareness,
                          com.zh.wechat.MomentPoster momentPoster,
                          com.zh.image.ImageGenClient imageGenClient,
                          com.zh.task.ReminderService reminderService,
                          com.zh.service.ImageGalleryService galleryService,
                          com.zh.task.GamificationService gamificationService,
                          com.zh.task.FlashbackService flashbackService,
                          com.zh.service.WordCloudService wordCloudService,
                          com.zh.agent.service.BlogApiClient blogApiClient,
                          com.zh.agent.service.WishApiClient wishApiClient,
                          @org.springframework.beans.factory.annotation.Qualifier("mediaExecutor") ExecutorService mediaExecutor) {
        this.aiService = aiService;
        this.bot = bot;
        this.sender = sender;
        this.groupChatGate = groupChatGate;
        this.throttleStore = throttleStore;
        this.historyStore = historyStore;
        this.proactiveGate = proactiveGate;
        this.stateManager = stateManager;
        this.petPushService = petPushService;
        this.qzonePoster = qzonePoster;
        this.qzoneGate = qzoneGate;
        this.qzoneAwareness = qzoneAwareness;
        this.momentPoster = momentPoster;
        this.imageGenClient = imageGenClient;
        this.reminderService = reminderService;
        this.galleryService = galleryService;
        this.gamificationService = gamificationService;
        this.flashbackService = flashbackService;
        this.wordCloudService = wordCloudService;
        this.blogApiClient = blogApiClient;
        this.wishApiClient = wishApiClient;
        this.mediaExecutor = mediaExecutor;
    }

    /** 停机时立刻中断在跑的消息任务（线程已设 daemon，双保险不阻塞 JVM 退出） */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    /**
     * 启动清扫（2026-11-05）：napcatFileProtocol 下语音/网图临时文件用后不即时删
     * （NapCat 收到 WS 帧后才异步读文件，立即删会读空），这里清掉 >24h 的旧文件。
     */
    @jakarta.annotation.PostConstruct
    public void sweepStaleMediaFiles() {
        sweepStale(new java.io.File(bot.getAudioDir()));
        sweepStale(new java.io.File(bot.getImageDir(), "tmp"));
    }

    private void sweepStale(java.io.File dir) {
        java.io.File[] files = dir.listFiles();
        if (files == null) return;
        long cutoff = System.currentTimeMillis() - 24L * 3600 * 1000;
        int n = 0;
        for (java.io.File f : files) {
            if (f.isFile() && f.lastModified() < cutoff && f.delete()) n++;
        }
        if (n > 0) log.info("🧹 启动清扫：清理过期媒体文件 {} 个（{}）", n, dir);
    }

    public void handle(String message) {
        try {
            executor.submit(() -> processMessage(message));
        } catch (java.util.concurrent.RejectedExecutionException e) {
            // 队列满 = 系统已经跟不上（LLM 慢 / 断线重连消息洪峰）。这里显式丢弃并记日志：
            // 不做无界堆积（会 OOM），也不在 WS 读线程上同步执行（会把 NapCat 心跳读堵死）。
            String brief = message != null && message.length() > 120
                    ? message.substring(0, 120) + "…" : String.valueOf(message);
            log.warn("🚦 消息队列已满（上限 {}），丢弃一条消息: {}", MSG_QUEUE_CAPACITY, brief);
        }
    }

    /** 触摸互动动作 → 反应提示（桌宠分区点击，PLAN §11.9；与戳一戳共用 10s 冷却） */
    private static final java.util.Map<String, String> TOUCH_PROMPTS = java.util.Map.of(
            "head_pat", "（系统提示：主人温柔地摸了摸你的头，请给出害羞又享受的反应）",
            "tickle", "（系统提示：主人戳了戳你的肚子挠你痒痒，请给出笑作一团躲开的效果）",
            "leg_poke", "（系统提示：主人戳了戳你的小腿，请给出跳起来瞪他的反应）");

    /**
     * 桌宠分区触摸（摸头/戳脸/挠痒痒，PLAN §11.9）：走与戳一戳相同的冷却与 AI 链路，
     * 好感度/记忆照常经 BOT_META 结算。
     */
    public void reactToTouch(long userId, String action) {
        if (userId == bot.getBlockedQq()) return;
        if (inPokeCooldown(userId)) return;
        String prompt = TOUCH_PROMPTS.getOrDefault(action == null ? "" : action,
                "（系统提示：对方戳了戳你的头像，请针对这个动作给出反应）");
        com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, prompt, false, 0L, "POKE");
        sendReply(ChatSession.ofPrivate(userId), reply, false);
    }

    /**
     * 戳一戳反应（NapCat notice 与桌宠 WS poke 共用入口，PLAN §11）。
     *
     * @param groupId  群号，0 表示私聊
     * @param targetId 被戳者；selfQq>0 时必须等于 bot 自己才反应
     */
    public void reactToPoke(long userId, long groupId, long targetId) {
        if (userId == bot.getBlockedQq()) return;
        long selfQq = bot.getSelfQq();
        if (selfQq > 0 && targetId != selfQq) return;

        boolean isGroupPoke = groupId > 0;
        ChatSession pokeSession = isGroupPoke ? ChatSession.ofGroup(groupId, userId) : ChatSession.ofPrivate(userId);

        if (inPokeCooldown(userId)) return;

        String pokePrompt = "（系统提示：对方戳了戳你的头像，请针对这个动作给出反应）";
        com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, pokePrompt, isGroupPoke, groupId, "POKE");
        sendReply(pokeSession, reply, false);
    }

    /**
     * 戳一戳/触摸冷却判定（2026-12-02 修复真 Bug）。
     * <p>
     * 原实现是「先 put(now) 再判断冷却」——每一次被抑制的戳都会把时间戳刷成 now，
     * 于是用户只要每 &lt;10s 戳一次，就永远满足「距上次不足 10s」，一条回复都拿不到。
     * 现在统一走 {@link #cooldownPassed}（merge 原子判定，冷却期内保留旧时间戳）。
     *
     * @return true = 仍在冷却期，本次应忽略
     */
    private boolean inPokeCooldown(long userId) {
        return !cooldownPassed(lastPokeAt, userId, POKE_COOLDOWN_MS);
    }

    /** 按用户增长的小 Map 软上限：超限整体清空（丢的只是冷却/重摇记账，无业务损失，且不会 OOM） */
    private static final int USER_MAP_SOFT_CAP = 5_000;

    /**
     * 冷却窗口原子判定（2026-12-02）：冷却期内保留旧时间戳，只有真正放行的那次才写入 now。
     * <p>
     * 用 {@code merge} 而不是 get+put，避免两个线程同时通过判定。
     *
     * @return true = 已过冷却，本次放行
     */
    private static boolean cooldownPassed(ConcurrentHashMap<Long, Long> map, long key, long cooldownMs) {
        if (map.size() > USER_MAP_SOFT_CAP) {
            map.clear();
        }
        long now = System.currentTimeMillis();
        Long effective = map.merge(key, now,
                (old, incoming) -> incoming - old < cooldownMs ? old : incoming);
        // merge 返回落库后的值：等于 now 说明本次抢到了窗口；否则说明还在冷却，时间戳未变
        return Long.valueOf(now).equals(effective);
    }

    // ===== 说说（PLAN §12）=====

    /**
     * 「发说说/发动态/发朋友圈」指令形态：发/发个/发条 + 说说/动态（QQ空间）或 朋友圈（微信，PLAN §13）
     */
    private static final java.util.regex.Pattern QZONE_CMD =
            java.util.regex.Pattern.compile("^发(个|条)?(说说|动态|朋友圈)");

    /**
     * 主人指令「发说说/发动态/发朋友圈 xxx」：xxx 为空则让她自己现写一条。
     * 显式指令不过闸（不算自决，不受日上限约束），但受各自总开关约束。
     * 命中指令返回 true（本次消息已被消费，不再走 AI 聊天回复）。
     */
    private boolean handleQzoneCommand(ChatSession session, long userId, String rawMessage) {
        if (session.isGroup() || userId != bot.getMasterQq()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        java.util.regex.Matcher m = QZONE_CMD.matcher(trimmed);
        if (!m.find()) return false;
        boolean isMoment = "朋友圈".equals(m.group(2));
        if (!bot.isQzoneEnabled()) {
            sender.sendPrivate(userId, "空间功能还没打开呢，去后台把 qzoneEnabled 打开嘛");
            return true;
        }
        if (isMoment && !bot.isWechatEnabled()) {
            sender.sendPrivate(userId, "微信还没接上呢，去后台把 wechatEnabled 打开嘛");
            return true;
        }

        String content = trimmed.replaceFirst("^发(个|条)?(说说|动态|朋友圈)[，,：:\\s]*", "").trim();
        String toPost = content;
        if (toPost.isEmpty()) {
            toPost = aiGenerateQzoneContent("（系统提示：主人让你自己发一条" + (isMoment ? "微信朋友圈" : "QQ空间说说")
                    + "。直接输出说说正文：第一人称、口语化、像随手发的那样，不超过80个字，"
                    + "不要带任何标签、不要@任何人、不要话题号。）");
            if (toPost == null) {
                sender.sendPrivate(userId, "……一时想不好发什么，等会儿再说啦");
                return true;
            }
        }

        if (isMoment) {
            // 朋友圈：MomentPoster 内部处理感知闭环；主人指令路径不过闸
            boolean ok = momentPoster.post(toPost, com.zh.wechat.MomentPoster.VIA_MASTER);
            sender.sendPrivate(userId, ok ? "发好啦，快去看✨" : "呜……那边没发出去，失败了");
            return true;
        }
        // PLAN §14 定稿：主人指令发说说同样默认配实时自拍（生图失败降级纯文字）；不过闸。
        // 2026-11-05 加固：生图 30~150s 绝不能占消息 worker（4 线程池会被占死）——
        // 先回执，"生图→发表→回执"整链移交 mediaExecutor（与聊天自拍同池排队）。
        sender.sendPrivate(userId, "收到，在发了，稍等哈✨");
        String postText = toPost;
        mediaExecutor.submit(() -> {
            byte[] shot = generateSelfie(null, null);
            boolean ok = qzonePoster.post(postText, shot);
            galleryService.saveGenerated(shot);
            if (ok) {
                // 感知闭环：让她记得自己按主人指令发了这条说说
                qzoneAwareness.onPosted(userId, postText, "主人指令");
            }
            sender.sendPrivate(userId, ok ? "发好啦，快去看✨" : "呜……那边没发出去，失败了");
        });
        return true;
    }

    // ===== 日程提醒（新增）=====

    /**
     * 提醒指令形态：句中含"提醒我/叫我起床/叫我起来/喊我起床"。
     * 只认私聊。注意锚定的是完整短语而非裸"叫我"——"叫我小幽就行"这类闲聊不会误命中；
     * 命中短语但解析不出时间（如"提醒我开会"）时追问时间，也算消费掉这条消息。
     */
    private static final Pattern REMINDER_CMD = Pattern.compile("提醒我|叫我起床|叫我起来|喊我起床|喊我起来");
    /** 取消形态："取消/删掉/别/不要 + (那个/之前那个)?提醒"（先于建提醒检查，防"别提醒我"误建） */
    private static final Pattern REMINDER_CANCEL = Pattern.compile("(取消|删掉|撤销|不要|别)[\\s，,]?(那个|之前那个|之前的)?[\\s，,]?(的)?提醒");
    /** 列表形态："提醒(列表/清单)" 或 "(有哪些/都定了什么)提醒" */
    private static final Pattern REMINDER_LIST = Pattern.compile("提醒(列表|清单)|(有哪些|都定了什么|都有什么)提醒");

    /**
     * 主人指令：日程提醒的建/取消/查。命中返回 true（消息已消费，不走 AI 聊天）；
     * 未命中返回 false 自然回落 LLM。
     */
    private boolean handleReminderCommand(ChatSession session, long userId, String rawMessage) {
        if (session.isGroup() || !bot.isReminderEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();

        if (REMINDER_CANCEL.matcher(trimmed).find()) {
            int n = reminderService.cancelAll(userId);
            sender.sendPrivate(userId, n > 0 ? "好啦，" + n + " 个提醒都删掉了，不吵你啦" : "你现在没有挂着提醒哦");
            return true;
        }
        if (REMINDER_LIST.matcher(trimmed).find()) {
            java.util.List<String> list = reminderService.listPending(userId);
            if (list.isEmpty()) {
                sender.sendPrivate(userId, "现在没有挂着提醒哦，要定一个吗？");
            } else {
                sender.sendPrivate(userId, "记着的提醒有这些：\n" + String.join("\n", list));
            }
            return true;
        }

        java.util.regex.Matcher m = REMINDER_CMD.matcher(trimmed);
        if (!m.find()) return false;

        com.zh.agent.component.ReminderParser.Parsed p =
                com.zh.agent.component.ReminderParser.parse(trimmed, java.time.LocalDateTime.now());
        if (p == null) {
            sender.sendPrivate(userId, "想让我什么时候提醒你呀？说个时间嘛，比如\"30分钟后\"或者\"明早八点\"");
            return true;
        }
        boolean ok = reminderService.add(userId, p.remindAt(), p.content());
        if (!ok) {
            sender.sendPrivate(userId, "挂着的提醒太多啦，先取消几个再定嘛");
            return true;
        }
        String content = p.content().isEmpty() ? com.zh.agent.component.ReminderParser.DEFAULT_CONTENT : p.content();
        sender.sendPrivate(userId, "记下啦！" + p.remindAt().format(java.time.format.DateTimeFormatter.ofPattern("M月d日 HH:mm"))
                + " 我会叫你" + (content.equals(com.zh.agent.component.ReminderParser.DEFAULT_CONTENT) ? "" : "：" + content) + "，到时候可别赖账！");
        return true;
    }

    // ===== 成就/每日任务查询（游戏化）=====

    private static final Pattern TASK_CMD = Pattern.compile("我的成就|成就列表|查看成就|今日任务|看任务|我的任务");

    /** 私聊查询成就进度 + 今日任务完成度；未命中回落 LLM */
    private boolean handleTaskCommand(ChatSession session, long userId, String rawMessage) {
        if (session.isGroup() || !bot.isGamificationEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (!TASK_CMD.matcher(trimmed).find()) return false;

        java.util.List<String> unlocked = gamificationService.unlockedCodes(userId);
        StringBuilder sb = new StringBuilder("🏆 成就进度 ").append(unlocked.size())
                .append("/").append(com.zh.agent.component.AchievementCatalog.ACHIEVEMENTS.size()).append("：");
        for (com.zh.agent.component.AchievementCatalog.Achievement a : com.zh.agent.component.AchievementCatalog.ACHIEVEMENTS) {
            sb.append(unlocked.contains(a.code()) ? "\n✅ " : "\n▫️ ").append(a.icon()).append(a.title()).append("｜").append(a.desc());
        }
        sb.append("\n\n📋 今日任务（完成各 +").append(com.zh.agent.component.AchievementCatalog.TASK_REWARD).append(" 好感）：");
        java.util.Map<String, Long> progress = gamificationService.todayProgress(userId);
        for (com.zh.agent.component.AchievementCatalog.TaskDef t : com.zh.agent.component.AchievementCatalog.TASKS) {
            long cur = progress.getOrDefault(t.code(), 0L);
            sb.append(cur >= t.target() ? "\n✅ " : "\n▫️ ").append(t.icon()).append(t.title())
                    .append("（").append(Math.min(cur, t.target())).append("/").append(t.target()).append("）");
        }
        sender.sendPrivate(userId, sb.toString());
        return true;
    }

    // ===== 趣味小指令：今日运势 / 今天吃什么（§15）=====

    private static final Pattern FORTUNE_CMD = Pattern.compile("今日运势|今天运势|运势签|抽个签");
    private static final Pattern FOOD_CMD = Pattern.compile("吃什么|吃啥|喝什么|喝啥");
    /** 重摇短语：只对当天已抽过"吃什么"的人、且消息很短时生效（防"交换/换衣服"误伤） */
    private static final Pattern FOOD_REROLL_CMD = Pattern.compile("^换(一个|个别的?|一家|别的)|再想想|不要这个");
    private static final Pattern DICE_CMD = Pattern.compile("掷骰子|扔骰子|骰子");
    /** 骰子面数（2026-12-02：提到静态常量，原来每次调用都 Pattern.compile） */
    private static final Pattern DICE_SIDES = Pattern.compile("(\\d{1,3})");
    private static final Pattern RPS_CMD = Pattern.compile("石头剪刀布|猜拳");
    /** 从原文提取用户出的拳；如「出石头」「剪刀！」 */
    private static final Pattern RPS_MOVE = Pattern.compile("石头|剪刀|布");
    private static final Pattern COIN_CMD = Pattern.compile("抛硬币|掷硬币|翻硬币|硬币");
    private static final Pattern CHOOSE_CMD = Pattern.compile("帮我选|选哪个|选啥|怎么选|选一个|选择困难|好纠结");
    private static final Pattern WORDCLOUD_CMD = Pattern.compile("词云|高频词|聊得最多的|我们聊过什么词");
    /** CQ 码里的图片 url（2026-12-02：提到静态常量，原来每条图片消息都 Pattern.compile） */
    private static final Pattern CQ_URL_PATTERN = Pattern.compile("url=([^,\\]]+)");
    /** 搜图接口返回体里的 "img":"..." 字段 */
    private static final Pattern IMG_JSON_PATTERN = Pattern.compile("\"img\":\"(.*?)\"");
    /** 小游戏随机源：每次现摇（区别于运势的按天固定 seed） */
    private final Random gameRandom = new Random();

    /**
     * 趣味小指令（§15）：今日运势 / 今天吃什么 / 掷骰子 / 石头剪刀布 / 抛硬币 / 帮我选 / 词云。
     * 命中返回 true（消息已消费，不走 AI 聊天）。
     * 降级死命令：fortuneEnabled=false 或吃食名单未配 → 返回 false 不消费，自然回落 LLM。
     * 运势/吃什么：纯函数 seed=userId+日期 → 同一人同天问几遍答案恒定；"换一个/再想想"只对当天
     * 已抽过的人生效，重摇换一家（attempt+1）。骰子/猜拳/硬币/帮我选：每次现摇，走 FunGames 纯函数。
     * 词云：WordCloudService 近 7 天 chat_log 聚合，素材不足/异常回落。
     */
    private boolean handleFunCommand(ChatSession session, long userId, String rawMessage) {
        if (!bot.isFortuneEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        java.time.LocalDate today = java.time.LocalDate.now();

        if (FORTUNE_CMD.matcher(trimmed).find()) {
            com.zh.agent.component.FortuneService.Fortune f = com.zh.agent.component.FortuneService.of(userId, today);
            sendBySession(session, userId, com.zh.agent.component.FortuneService.render(f, today));
            return true;
        }

        if (DICE_CMD.matcher(trimmed).find()) {
            // 「骰子100」/「100面骰子」可指定面数；不带数字默认 d6
            int sides = 6;
            java.util.regex.Matcher sm = DICE_SIDES.matcher(trimmed);
            if (sm.find()) sides = Integer.parseInt(sm.group(1));
            int v = com.zh.agent.component.FunGames.rollDice(gameRandom, sides);
            // 2026-12-02 修复：显示面数必须与 rollDice 实际面数一致（<2 面 rollDice 内部按 6 面掷），
            // 原来显示 min(max(sides,2),100) 会导致「骰子1」显示 d2 却掷出 1~6。
            int shown = sides < 2 ? 6 : Math.min(sides, 100);
            sendBySession(session, userId, "🎲 d" + shown + " → 掷出了 " + v + " 点！");
            return true;
        }
        if (RPS_CMD.matcher(trimmed).find()) {
            // 剥掉"石头剪刀布/猜拳"本词再找出拳，防止邀请语被当成出了石头
            String rest = RPS_CMD.matcher(trimmed).replaceFirst("").trim();
            java.util.regex.Matcher mm = RPS_MOVE.matcher(rest);
            String userMove = mm.find() ? mm.group() : null;
            if (userMove == null) {
                sendBySession(session, userId, "来！说\"出石头/出剪刀/出布\"，我等着呢～");
                return true;
            }
            String herHand = com.zh.agent.component.FunGames.rpsHand(gameRandom);
            int result = com.zh.agent.component.FunGames.rpsJudge(userMove, herHand);
            String verdict = result > 0 ? "你赢了，哼，算你运气好" : result == 0 ? "平局！再来一把肯定是我赢" : "耶我赢啦～承让承让喵";
            sendBySession(session, userId, "我出【" + herHand + "】！" + verdict);
            return true;
        }
        if (COIN_CMD.matcher(trimmed).find()) {
            sendBySession(session, userId, "🪙 硬币转啊转——是【" + com.zh.agent.component.FunGames.flipCoin(gameRandom) + "】！");
            return true;
        }
        if (CHOOSE_CMD.matcher(trimmed).find()) {
            java.util.List<String> options = com.zh.agent.component.FunGames.splitOptions(trimmed);
            if (options.isEmpty()) return false; // 拆不出两个选项：不消费，回落 AI 帮分析
            String pick = com.zh.agent.component.FunGames.choose(options, gameRandom);
            sendBySession(session, userId, "帮你选好了：【" + pick + "】！别纠结了，听我的准没错喵");
            return true;
        }
        if (WORDCLOUD_CMD.matcher(trimmed).find()) {
            java.util.List<com.zh.agent.component.WordCloud.Word> top = wordCloudService.weeklyTop(userId);
            if (top.isEmpty()) return false; // 素材不足/查询异常：不消费，回落 AI
            sendBySession(session, userId, com.zh.agent.component.WordCloud.render(top, com.zh.service.WordCloudService.WINDOW_DAYS));
            return true;
        }

        long[] state = foodPickState.get(userId);
        boolean reroll = state != null && state[0] == today.toEpochDay() && trimmed.length() <= 8
                && FOOD_REROLL_CMD.matcher(trimmed).find();
        if (reroll) {
            int attempt = (int) state[1] + 1;
            String food = com.zh.agent.component.FoodPicker.pick(bot.getFoodList(), userId, today, attempt);
            if (food == null) return false; // 名单被清空：不消费，回落 AI
            foodPickState.put(userId, new long[]{today.toEpochDay(), attempt});
            sendBySession(session, userId, "那换一个！【" + food + "】，就它了喵");
            return true;
        }
        if (FOOD_CMD.matcher(trimmed).find()) {
            int attempt = attemptOf(userId, today);
            String food = com.zh.agent.component.FoodPicker.pick(bot.getFoodList(), userId, today, attempt);
            if (food == null) return false; // 名单没配：不消费，回落 AI
            // 2026-12-02 修复：首次提问也必须记账。原来只有 reroll 分支才 put，导致 state 恒为 null，
            // 上面的 reroll 判定（要求 state != null）永远不成立 —— 「换一个」这个功能实际是死的。
            if (foodPickState.size() > USER_MAP_SOFT_CAP) {
                foodPickState.clear();
            }
            foodPickState.put(userId, new long[]{today.toEpochDay(), attempt});
            sendBySession(session, userId, "今天吃【" + food + "】！就它了，不许反悔喵");
            return true;
        }
        return false;
    }

    /** 当天重摇次数（跨天自动归零）；首次提问恒 0，保"同人同天同答案" */
    private int attemptOf(long userId, java.time.LocalDate today) {
        long[] v = foodPickState.get(userId);
        return (v != null && v[0] == today.toEpochDay()) ? (int) v[1] : 0;
    }

    // ===== 回忆杀（§16 时光回忆）=====

    private static final Pattern FLASHBACK_CMD =
            Pattern.compile("回忆杀|那年今日|一年前的今天|时光机|我们以前聊过什么|以前的我们");

    /** 回忆杀类指令冷却（每次触发要跑 3~4 个 SQL，防连发刷库）；与"认识多久"共用一条冷却 */
    private static final long FLASHBACK_COOLDOWN_MS = 30_000;
    private final ConcurrentHashMap<Long, Long> lastFlashbackAt = new ConcurrentHashMap<>();

    /** 冷却判定：冷却内返回 true（已消费、回轻提示不查库）；放行则刷新记账 */
    private boolean flashbackOnCooldown(long userId) {
        // 2026-12-02 修复：原实现同样是「先 put 再判」，连续追问会把冷却时间戳一路刷新，
        // 结果每 10 秒问一次的用户永远被拦在冷却里。改走统一的原子判定。
        return !cooldownPassed(lastFlashbackAt, userId, FLASHBACK_COOLDOWN_MS);
    }

    /** 重摇记账（同 §15 foodPickState 模式）：[epochDay, attempt]，跨天自动归零 */
    private final ConcurrentHashMap<Long, long[]> flashbackPickState = new ConcurrentHashMap<>();

    /** 重摇短语：只对当天已翻过回忆的人、且消息很短时生效（防"再来点吃的"误伤——吃食走 §15 自己的重摇） */
    private static final Pattern FLASHBACK_REROLL_CMD = Pattern.compile("再来点|换一批|再翻翻|还有吗");

    private int flashbackAttemptOf(long userId, java.time.LocalDate today) {
        long[] v = flashbackPickState.get(userId);
        return (v != null && v[0] == today.toEpochDay()) ? (int) v[1] : 0;
    }

    /**
     * 回忆杀（§16）：「回忆杀/那年今日/时光机」→ 从历史聊天挖 N 天前的旧消息；
     * 「再来点/换一批」（限短消息且当天翻过）→ 同天重摇换一批（attempt+1）。
     * 开关关 / 天数没配 / 没挖到素材 → 返回 false 不消费，自然回落 LLM（降级死命令）；
     * 冷却内消费消息回轻提示（不再打库）。
     */
    private boolean handleFlashbackCommand(ChatSession session, long userId, String rawMessage) {
        if (!flashbackService.available()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        java.time.LocalDate today = java.time.LocalDate.now();

        int attempt = flashbackAttemptOf(userId, today);
        boolean reroll = attempt > 0 && trimmed.length() <= 8
                && FLASHBACK_REROLL_CMD.matcher(trimmed).find();
        boolean firstDraw = FLASHBACK_CMD.matcher(trimmed).find();
        if (!firstDraw && !reroll) return false;
        if (flashbackOnCooldown(userId)) {
            sendBySession(session, userId, "刚翻过回忆啦，歇 30 秒再来找我要新的喵～");
            return true;
        }
        if (firstDraw) attempt = 0;
        if (flashbackPickState.size() > USER_MAP_SOFT_CAP) {
            flashbackPickState.clear();
        }
        flashbackPickState.put(userId, new long[]{today.toEpochDay(), attempt + 1});
        String text = flashbackService.recall(userId, today, attempt);
        if (text == null) return false;
        sendBySession(session, userId, text);
        return true;
    }

    // ===== 认识多久（§16 回忆杀家族）=====

    private static final Pattern FRIENDSHIP_CMD =
            Pattern.compile("认识多久|认识几天|认识多长时间|第一次聊天|第一次说话");

    /** 「我们认识多久了」→ chat_log 最早一条算相识天数；开关关/无记录不消费，回落 LLM；与回忆杀共用冷却 */
    private boolean handleFriendshipCommand(ChatSession session, long userId, String rawMessage) {
        if (!flashbackService.available()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (!FRIENDSHIP_CMD.matcher(trimmed).find()) return false;
        if (flashbackOnCooldown(userId)) {
            sendBySession(session, userId, "刚聊过这个啦，先消化一下嘛～");
            return true;
        }
        String text = flashbackService.firstMet(userId, java.time.LocalDate.now());
        if (text == null) return false;
        sendBySession(session, userId, text);
        return true;
    }

    // ===== 博客情报（B3 博客联动）=====

    /** 「博客」单独说也触发；带"博客"二字的普通聊天（如"你的博客叫啥"）不误伤 */
    private static final Pattern BLOG_CMD =
            Pattern.compile("最新文章|最新博客|博客更新|^博客$|看看博客|博客里(有|写)(了|啥|什么)?");

    /**
     * 博客情报（B3）：「博客/最新文章」→ 博客公开 API 拉最新 N 篇（标题+阅读量+链接）。
     * 开关关 / 接口失败 / 没文章 → 返回 false 不消费，自然回落 LLM（降级死命令）。
     */
    private boolean handleBlogCommand(ChatSession session, long userId, String rawMessage) {
        if (!bot.isBlogInfoEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (!BLOG_CMD.matcher(trimmed).find()) return false;
        java.util.List<com.zh.agent.service.BlogApiClient.PostBrief> posts =
                blogApiClient.fetchLatest(bot.getBlogInfoCount());
        if (posts == null || posts.isEmpty()) return false; // 博客不可用/没文章：不消费，回落 AI
        sendBySession(session, userId, com.zh.agent.service.BlogApiClient.render(bot.getBlogSiteUrl(), posts));
        return true;
    }

    /** 按会话路由发文本：群聊发群、私聊发人（防串频道，同 ChatSession 约定） */
    private void sendBySession(ChatSession session, long userId, String text) {
        if (session.isGroup()) sender.sendGroup(session.getGroupId(), text);
        else sender.sendPrivate(userId, text);
    }

    // ===== QQ 许愿直达（B2 博客联动）=====

    /**
     * 「许愿 xxx」→ 博客许愿墙 API（B2）。
     * 限频：发提示并消费消息（防连点刷屏）；接口失败：不消费回落 LLM（降级死命令，T3 上线前=没这功能）。
     */
    private boolean handleWishCommand(ChatSession session, long userId, String rawMessage, String qqNickname) {
        if (!bot.isBlogWishEnabled()) return false;
        com.zh.agent.service.WishApiClient.WishInput input =
                com.zh.agent.service.WishApiClient.parseInput(rawMessage);
        if (input == null) {
            // 光杆「许愿」（无内容）：发格式提示并消费，不静默落 LLM（2026-11-07 B5 真机教训）；
            // 前置聊天里的"想许愿"等仍不消费，自然回落 LLM。
            if (com.zh.agent.service.WishApiClient.isBareWish(rawMessage)) {
                sendBySession(session, userId, com.zh.agent.service.WishApiClient.renderHintReply(
                        com.zh.agent.service.WishApiClient.clampLimit(bot.getBlogWishDailyLimit())));
                return true;
            }
            return false;
        }
        String nickname = com.zh.agent.service.WishApiClient.normalizeNickname(input.nickname(), qqNickname, userId);
        String content = input.content();
        com.zh.agent.service.WishApiClient.WishResult result = wishApiClient.wish(userId, nickname, content);
        switch (result.kind()) {
            case OK -> sendBySession(session, userId, com.zh.agent.service.WishApiClient.renderReply(
                    wishApiClient.wishWallUrl(), content,
                    com.zh.agent.service.WishApiClient.clampLimit(bot.getBlogWishDailyLimit())
                            - wishApiClient.getUsed(userId, java.time.LocalDate.now())));
            case LIMIT -> sendBySession(session, userId, com.zh.agent.service.WishApiClient.renderLimitReply(
                    com.zh.agent.service.WishApiClient.clampLimit(bot.getBlogWishDailyLimit())));
            case FAIL -> {
                log.warn("🌟 许愿墙接口不可用，许愿指令不消费回落 LLM: user={}", userId);
                return false;
            }
        }
        return true;
    }

    /** 本轮回复没全送达时，把历史里那条 assistant 改成“实际发出的部分”，避免她以为整段都说了 */
    private void confirmReplyDelivered(ChatSession session, String fullReply, boolean delivered,
                                       java.util.List<String> deliveredParts, int totalSegments) {
        if (fullReply == null || fullReply.isBlank()) {
            return;
        }
        String key = com.zh.state.HistoryStore.sessionKeyOf(
                session.getUserId(), session.isGroup(), session.getGroupId());
        if (deliveredParts.isEmpty()) {
            if (historyStore.removeLastAssistantIfMatches(key, fullReply)) {
                log.warn("📤 本轮回复未送达（NapCat 不可用？），已回滚上下文: {}", fullReply);
            }
            return;
        }
        if (delivered && deliveredParts.size() < totalSegments) {
            String sent = String.join("，", deliveredParts) + "（后面没发出去）";
            if (historyStore.overwriteLastAssistantIfMatches(key, fullReply, sent)) {
                log.warn("📤 回复只送达 {}/{} 段，已把上下文改成实际发出的内容", deliveredParts.size(), totalSegments);
            }
        }
    }

    /** 让 AI 现写一条说说正文；输出统一走 QzoneTexts.normalize 清洗（拒绝/标签/竖线），失败返回 null */
    private String aiGenerateQzoneContent(String trigger) {
        try {
            return com.zh.qzone.QzoneTexts.normalize(
                    aiService.generateOffline(bot.getMasterQq(), trigger));
        } catch (Exception e) {
            log.warn("📭 说说内容生成失败: {}", e.getMessage());
            return null;
        }
    }

    // 维护一个搜索源列表（以后想加百度、360，直接往这里塞就行）
    private final List<ImageSearcher> searchers = Arrays.asList(
            new BaiduSearcher(httpClient)
    );

    // 每个会话的“发送代次”：新消息一到就 +1，正在分段发送的旧回复发现代次变了就停手
    private final ConcurrentHashMap<String, Long> replyEpochs = new ConcurrentHashMap<>();

    private String replyKey(ChatSession session) {
        return session.isGroup() ? "g:" + session.getGroupId() : "p:" + session.getUserId();
    }

    private long bumpReplyEpoch(ChatSession session) {
        // 上限保护（2026-11-05）：epoch 只用于打断判定，清零最多损失一轮"过期回复不发送"精度
        if (replyEpochs.size() > 10_000) {
            replyEpochs.clear();
        }
        return replyEpochs.merge(replyKey(session), 1L, Long::sum);
    }

    private boolean isLatestReply(ChatSession session, long epoch) {
        return epoch == replyEpochs.getOrDefault(replyKey(session), 0L);
    }

    private void processMessage(String message) {
        try {
            JsonNode data = mapper.readTree(message);
            String postType = data.path("post_type").asText("");

            // ===== 戳一戳 =====
            if ("notice".equals(postType) && "notify".equals(data.path("notice_type").asText(""))) {
                if ("poke".equals(data.path("sub_type").asText(""))) {
                    reactToPoke(data.path("user_id").asLong(),
                            data.has("group_id") ? data.path("group_id").asLong() : 0L,
                            data.path("target_id").asLong());
                }
                return;
            }

            if (!"message".equals(postType)) return;

            JsonNode senderNode = data.path("sender");
            long userId = senderNode.path("user_id").asLong();
            String rawMessage = data.path("raw_message").asText("");
            String nickname = senderNode.path("nickname").asText("Unknown");
            // OneBot CQ 码 → 可读文本（2026-11-16）：表情 [CQ:face,id=11,raw={...}] 直接喂给模型会读不懂，
            // 图片/语音同理；这里统一转成 [表情:发怒] / [图片] / [语音]，普通文字与 Unicode emoji 原样保留。
            String userText = CqCodeParser.toPlainText(rawMessage);
            if (userText.isBlank() && !rawMessage.isBlank()) {
                userText = "[消息]";
            }

            boolean isGroupMsg = "group".equals(data.path("message_type").asText("private"));
            long groupId = isGroupMsg ? data.path("group_id").asLong() : 0L;
            ChatSession session = isGroupMsg ? ChatSession.ofGroup(groupId, userId) : ChatSession.ofPrivate(userId);

            if (userId == bot.getBlockedQq()) return;

            String msgId = data.path("message_id").asText("");
            if (!msgId.isEmpty() && !trackMessageId(msgId)) return;

            if (session.isGroup() && !groupChatGate.shouldReply(session, userText)) return;

            if (session.isGroup() && !throttleStore.tryAcquireGroupQuota(groupId)) return;

            // P3（PLAN §3.2）：消息通过全部闸门后写活跃锁（TTL 300s）+ 当日消息数（疲劳度共用）。
            // 内部已捕获异常只记日志，绝不阻塞聊天主流程。
            proactiveGate.markUserActive(userId);

            // 桌宠联动（PLAN §11）：收到消息 → 桌宠播"注意到"动画；内部吞异常，不影响主流程
            petPushService.onMessage(userId, nickname, isGroupMsg, userText);

            // 主人指令：发说说（PLAN §12）。命中则直接执行并回执，不再走 AI 聊天回复
            if (handleQzoneCommand(session, userId, userText)) return;

            // 日程提醒（新增）：提醒我/叫我起床 → 存库到点主动消息；未命中自然回落 LLM
            if (handleReminderCommand(session, userId, userText)) return;

            // 成就/任务查询（游戏化）：我的成就/今日任务
            if (handleTaskCommand(session, userId, userText)) return;

            // 趣味小指令（§15）：今日运势/今天吃什么；开关关或名单没配自然回落 LLM
            if (handleFunCommand(session, userId, userText)) return;

            // 回忆杀（§16）：回忆杀/那年今日/时光机；没素材或开关关自然回落 LLM
            if (handleFlashbackCommand(session, userId, userText)) return;

            // 认识多久（§16 回忆杀家族）：我们认识多久了/第一次聊天
            if (handleFriendshipCommand(session, userId, userText)) return;

            // 博客情报（B3）：博客/最新文章 → 博客公开 API；开关关或接口不可用自然回落 LLM
            if (handleBlogCommand(session, userId, userText)) return;

            // QQ 许愿直达（B2）：许愿 xxx → 博客许愿墙 API；开关关/解析不出内容/接口挂自然回落 LLM
            if (handleWishCommand(session, userId, userText, nickname)) return;

            boolean wantsPhoto = isRequestingPhoto(userText);
            // 上限保护（2026-11-05）：version 只用于本轮打断判定，清零最多损失一轮打断精度
            if (userVersions.size() > 10_000) {
                userVersions.clear();
            }
            long version = userVersions.merge(userId, 1L, Long::sum);

            // 🚨 新消息到达：先掐掉这个会话里还在分段发送的旧回复，保证"最新一句"优先
            bumpReplyEpoch(session);

            com.zh.agent.component.ReplyResult reply;
            String imageUrl = extractImageUrl(rawMessage);
            if (imageUrl != null) {
                reply = aiService.getVisionReply(userId, userText, imageUrl, isGroupMsg, groupId);
            } else {
                reply = aiService.getAIReply(userId, userText, isGroupMsg, groupId, "CHAT");
            }

            if (userVersions.get(userId) != version) return;

            sendReply(session, reply, wantsPhoto);

            // 游戏化（成就+每日任务）：回复送达后异步评估，不阻塞、内部吞异常
            gamificationService.onChatRound(userId, userText);

        } catch (Exception e) {
            log.error("消息处理失败", e);
        }
    }

    private boolean trackMessageId(String msgId) {
        if (seenMessageIds.putIfAbsent(msgId, Boolean.TRUE) != null) return false;
        seenMessageOrder.add(msgId);
        while (seenMessageOrder.size() > MAX_TRACKED_MESSAGES) {
            String oldest = seenMessageOrder.poll();
            if (oldest != null) seenMessageIds.remove(oldest);
        }
        return true;
    }

    public void sendReply(ChatSession session, com.zh.agent.component.ReplyResult result, boolean wantsPhoto) {
        try {
            if (result == null || result.isBlank()) {
                sendMessage(session, DEFAULT_REPLIES[random.nextInt(DEFAULT_REPLIES.length)]);
                return;
            }
            String reply = result.text();
            com.zh.tts.TtsParam ttsParam = result.tts();

            // 1. 统一走 ReplyTagParser：四类标签互斥，cleanText 一次扫描完成（P0 重构）
            ReplyTagParser.ReplyTags tags = tagParser.parse(reply);

            // 桌宠联动（PLAN §11）：回复发出 → 桌宠播说话动画 + 气泡 + 状态同步；
            // displayText 按段换行拼接（cleanText 保留的 | 不该出现在桌宠气泡上）
            petPushService.onReply(session.getUserId(), tags.displayText());
            String searchKeyword = tags.searchKeyword();
            boolean hasSelfie = tags.selfie();
            String emotion = tags.emotion();

            // 2. 纯文本
            String cleanText = tags.cleanText();

            // 3. 发送分段（段间模拟真人打字停顿，别让几条消息同一瞬间炸出去）
            // 2026-11-02：语音改为「逐段」由模型决定 —— 哪一段带 [voice] 就发成语音，
            // 一条回复里可以有多条语音（模型加几个 [voice] 就发几条）。
            // 旧逻辑 `segments.size() > 1 && !hasAnyImageTag() && random.nextInt(100) < 100`
            // 有两个硬伤：① 概率项恒为 true；② 情绪标签也算"图标签" → 带 [shy] 就永远发不出语音。
            List<ReplyTagParser.ReplySegment> segments = tags.segments();
            // P5（PLAN §5.5）：语音情绪三级回退 —— ① 回复情绪标签 ② mood_today ③ 预设 daily 兜底
            String voiceEmotion = resolveVoiceEmotion(session, emotion);
            // 一轮只给历史打一次 [语音] 标记（多段语音时避免重复写 Redis）
            java.util.concurrent.atomic.AtomicBoolean voiceMarked = new java.util.concurrent.atomic.AtomicBoolean(false);

            long epoch = bumpReplyEpoch(session);
            List<String> sentParts = new java.util.ArrayList<>();
            // 语音合成是异步且慢（本地 GPT-SoVITS 约 3~12s）。一旦本轮出现语音，
            // 后续分段必须排在它后面执行，否则会出现"文字先到、语音后到"的错序。
            // null 表示本轮还没有语音，保持原来的同步发送语义不变。
            java.util.concurrent.CompletableFuture<Void> voiceChain = null;
            // 投递确认（2026-11-16）：NapCat 掉线时 send/sendVoice 会返回 false，本轮可能一个气泡都没发出去；
            // 若如此，把 assistant 从上下文回滚，避免她以为自己说过。
            java.util.concurrent.atomic.AtomicBoolean delivered = new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.List<String> deliveredParts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            for (int i = 0; i < segments.size(); i++) {
                if (!isLatestReply(session, epoch)) {
                    log.info("⏹️ 会话 {} 来了新消息，放弃剩余分段", replyKey(session));
                    markReplyInterrupted(session, sentParts);
                    return;
                }
                ReplyTagParser.ReplySegment segment = segments.get(i);
                String part = segment.text();
                if (segment.voice()) {
                    voiceChain = chainSend(voiceChain, () -> {
                        if (sendVoice(session, part, ttsParam, voiceEmotion, voiceMarked)) {
                            delivered.set(true);
                            deliveredParts.add(part);
                        }
                    });
                } else if (voiceChain == null) {
                    if (sendMessage(session, part)) {
                        delivered.set(true);
                        deliveredParts.add(part);
                    }
                } else {
                    // 前面还有语音没发完：排队，保证"语音在前、文字在后"；
                    // 真正发送前再确认一次是不是最新回复，避免排队期间来了新消息还发旧内容
                    voiceChain = chainSend(voiceChain, () -> {
                        if (isLatestReply(session, epoch)) {
                            if (sendMessage(session, part)) {
                                delivered.set(true);
                                deliveredParts.add(part);
                            }
                        } else {
                            log.info("⏹️ 语音排队期间来了新消息，丢弃该段文字: {}", part);
                        }
                    });
                }
                sentParts.add(part);
                if (i < segments.size() - 1 && !pauseLikeTyping(session, epoch, part)) {
                    log.info("⏹️ 分段发送途中被新消息打断，停止剩余分段");
                    markReplyInterrupted(session, sentParts);
                    return;
                }
            }

            // 4. 说说/朋友圈不再由聊天回合触发（2026-11-16 定案）：删掉 [zone]/[moment] 自决发表，
            // 改由 QzoneSpontaneousTask 在后台随机、且主人安静时才可能发（更像真人想到才发）。
            Runnable confirmDelivery = () -> confirmReplyDelivered(session, reply, delivered.get(), deliveredParts, segments.size());
            if (voiceChain == null) {
                confirmDelivery.run();
            } else {
                voiceChain = chainSend(voiceChain, confirmDelivery);
            }

            // 5. 🚨 纯看 AI 脸色发图（配图前停顿一下，别和最后一句同时砸过去）
            // 情况 A：AI 要全网搜图（搜图 + 下载属媒体外呼，移交 mediaExecutor，P0）
            if (searchKeyword != null) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹️ 配图前被新消息打断，跳过配图");
                    return;
                }
                String keyword = searchKeyword;
                submitAfterVoice(voiceChain, () -> sendWebImage(session, keyword));
                return; // 发完搜图就结束
            }

            // 情况 B：AI 要发自拍（群聊除外）。PLAN §14：优先 ComfyUI + 角色 LoRA 实时生成，
            // 失败/超时/开关关闭 → 降级回静态库存图（降级死命令，聊天永不因生图卡死）。
            // 生图耗时 30~90s，属媒体外呼，挂 mediaExecutor（经 voiceChain 保证在语音之后）。
            if (hasSelfie && !session.isGroup()) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹️ 配图前被新消息打断，跳过配图");
                    return;
                }
                String selfieScene = tags.selfieScene();
                long selfieUserId = session.getUserId();
                String selfieClean = cleanText;
                String selfieEmotion = emotion; // 情绪联动：聊天情绪决定照片表情（2026-11-03）
                Runnable sendSelfie = () -> {
                    byte[] generated = generateSelfie(selfieScene, selfieEmotion);
                    if (generated != null) {
                        String saved = galleryService.saveGenerated(generated);
                        if (!sendImageFile(session, saved)) {
                            sendImageBytes(session, generated);
                        }
                        overwriteMemory(selfieUserId, selfieClean);
                        return;
                    }
                    log.info("🖼️ 实时生图不可用或失败，回退静态库存自拍（降级死命令）");
                    File selfie = findSelfie();
                    if (selfie != null) {
                        sendImage(session, selfie);
                        overwriteMemory(selfieUserId, selfieClean);
                    }
                };
                if (voiceChain == null) {
                    mediaExecutor.submit(sendSelfie);
                } else {
                    chainSend(voiceChain, sendSelfie);
                }
                return; // 发完自拍就结束
            }

            // 情况 B2：AI 要发表情包（PLAN §14，群聊私聊都可用——表情包是群聊利器）。
            // 生成失败静默放弃（群聊没有静态表情包库存可回退，文字已在前面发出，不缺这一条）。
            if (tags.meme()) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹️ 配图前被新消息打断，跳过配图");
                    return;
                }
                String expression = tags.memeContent();
                Runnable sendMeme = () -> {
                    byte[] generated = imageGenClient.generate("meme.json",
                            com.zh.image.ImagePrompts.composeMeme(expression));
                    if (generated != null) {
                        String saved = galleryService.saveGenerated(generated);
                        if (!sendImageFile(session, saved)) {
                            sendImageBytes(session, generated);
                        }
                        log.info("🖼️ 表情包已生成发送");
                        // 她发出去的表情包也要进上下文，否则下轮不知道自己发过
                        historyStore.appendAssistant(
                                com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                                "（我刚发了一张表情包）");
                    } else {
                        log.info("🖼️ 表情包生成不可用或失败，静默放弃（降级死命令）");
                    }
                };
                submitAfterVoice(voiceChain, sendMeme);
                return; // 发完表情包就结束
            }

        } catch (Exception e) {
            log.error("发送回复失败", e);
        }
    }


    /**
     * 模拟真人打字：基础停顿 0.6~1.3 秒，再按上一段字数加 45~90ms/字，单次封顶 4 秒。
     * 停顿期间会持续检查"发送代次"，该会话一旦来了新消息就立刻返回 false 中断。
     */
    private boolean pauseLikeTyping(ChatSession session, long epoch, String sentText) {
        long delay = 600 + random.nextInt(700) + (long) sentText.length() * (45 + random.nextInt(45));
        long deadline = System.currentTimeMillis() + Math.min(delay, 4000);
        try {
            while (System.currentTimeMillis() < deadline) {
                if (!isLatestReply(session, epoch)) return false;
                Thread.sleep(Math.min(100, Math.max(1, deadline - System.currentTimeMillis())));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // 保留中断标记，避免吞掉停止信号
            return false;
        }
        return isLatestReply(session, epoch);
    }

    /**
     * 配图前的短停顿（0.4~0.9 秒），期间来了新消息同样会被打断。
     */
    private boolean pauseBeforeImage(ChatSession session, long epoch) {
        long deadline = System.currentTimeMillis() + 400 + random.nextInt(500);
        try {
            while (System.currentTimeMillis() < deadline) {
                if (!isLatestReply(session, epoch)) return false;
                Thread.sleep(Math.min(100, Math.max(1, deadline - System.currentTimeMillis())));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
        return isLatestReply(session, epoch);
    }

    /**
     * 回复被新消息打断时，把上下文里那条 assistant 消息改写成"实际发出去的部分"，
     * 这样她下一轮会知道自己刚才话没说完，而不是以为整段都发出去了。
     */
    private void markReplyInterrupted(ChatSession session, List<String> sentParts) {
        try {
            String sent = String.join("，", sentParts);
            String note = sent.isEmpty()
                    ? "（还没来得及开口，就被新消息打断了）"
                    : sent + "（话说到一半，被新消息打断，剩下的没发出去）";
            historyStore.overwriteLastAssistant(
                    com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                    note);
            log.info("✂️ 已把被打断的回复截断到上下文（实际发出 {} 段）", sentParts.size());
        } catch (Exception e) {
            log.warn("截断被打断回复失败: {}", e.getMessage());
        }
    }


    /**
     * 🚨 终极搜图引擎：360 主源 + 百度备用源，多候选重试
     */
    private void sendWebImage(ChatSession session, String keyword) {
        // 1. 绝对不截断，原汁原味去搜，只清理空格
        String cleanKeyword = keyword.trim().replaceAll("\\s+", "");
        if (cleanKeyword.isEmpty()) return;

        log.info("🔍 最终发起搜图的关键词: [{}]", cleanKeyword);

        // 2. 主源：360 图片（无需 cookie，风控弱）
        if (trySendImage(session, search360(cleanKeyword), "360")) {
            return;
        }

        // 3. 备用源：百度（机房 IP 可能被风控，失败就跳过）
        for (ImageSearcher searcher : searchers) {
            try {
                List<String> urls = searcher.search(cleanKeyword);
                log.info("🔁 {} 返回 {} 个候选", searcher.getName(), urls == null ? 0 : urls.size());
                if (trySendImage(session, urls, searcher.getName())) {
                    // 搜图也是她自己的行为：记一笔，避免下轮像没发过一样
                    historyStore.appendAssistant(
                            com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                            "（我刚发了一张网上找的图）");
                    return;
                }
            } catch (Exception e) {
                log.warn("⚠️ {} 搜图失败: {}", searcher.getName(), e.getMessage());
            }
        }

        log.warn("❌ 全网搜图彻底失败，触发静默放弃！");
    }

    /** 360 图片的 JSON 接口（字段为 img，老字段 imgurl 已废弃） */
    private List<String> search360(String cleanKeyword) {
        List<String> candidates = new java.util.ArrayList<>();
        try {
            // 地址/UA/Referer 可配（铁律④，bot-config.json imageSearchApiUrl 等）
            String apiUrl = bot.getImageSearchApiUrl() + "?q=" + java.net.URLEncoder.encode(cleanKeyword, java.nio.charset.StandardCharsets.UTF_8) + "&pn=0&rn=10";

            Request request = new Request.Builder()
                    .url(apiUrl)
                    .addHeader("User-Agent", bot.getImageSearchUserAgent())
                    .addHeader("Referer", bot.getImageSearchReferer())
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    String json = response.body().string();
                    java.util.regex.Matcher matcher = IMG_JSON_PATTERN.matcher(json);
                    while (matcher.find()) {
                        candidates.add(matcher.group(1).replace("\\/", "/"));
                    }
                }
            }
        } catch (Exception e) {
            log.error("❌ 360搜图异常", e);
        }
        return candidates;
    }

    /** 按顺序尝试候选图，单张 404 / 防盗链就换下一张 */
    private boolean trySendImage(ChatSession session, List<String> urls, String source) {
        if (urls == null || urls.isEmpty()) return false;
        int limit = Math.min(urls.size(), 3);
        for (int i = 0; i < limit; i++) {
            String imgUrl = urls.get(i);
            log.info("🖼 [{}] 尝试第 {} 张: {}", source, i + 1, imgUrl);
            if (downloadAndSendBase64(session, imgUrl)) {
                return true;
            }
        }
        return false;
    }


    private boolean downloadAndSendBase64(ChatSession session, String imgUrl) {
        try {
            log.info("⬇️ 正在下载网络图片...");

            // 🚨 核心修复：使用 URI 解析出纯正的域名作为 Referer，防止中文报错
            String referer = "";
            try {
                java.net.URI uri = new java.net.URI(imgUrl);
                referer = uri.getScheme() + "://" + uri.getHost();
            } catch (Exception ignored) {
            }

            Request request = new Request.Builder()
                    // OkHttp 会自动对 url 中的中文进行转码处理
                    .url(imgUrl)
                    .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .addHeader("Referer", referer) // 这里传的是解析后的纯英文域名
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {
                    // 2026-12-02 修复：先看 Content-Length，再用有界读兜住 chunked 响应。
                    // 原实现 body().bytes() 读全量后才判 5MB，超大图会先整个进堆。
                    if (response.body().contentLength() > MAX_DOWNLOAD_IMAGE_BYTES) {
                        log.warn("⚠️ 图片超过 5MB，放弃发送");
                        return false;
                    }
                    byte[] bytes = com.zh.util.BoundedStreams.readAtMost(
                            response.body().byteStream(), MAX_DOWNLOAD_IMAGE_BYTES);
                    if (bytes == null) {
                        log.warn("⚠️ 图片超过 5MB，放弃发送");
                        return false;
                    }
                    log.info("✅ 图片下载成功，大小: {} KB", bytes.length / 1024);
                    // napcatFileProtocol 快速路径：落盘后 file:// 直发，免 base64 多份拷贝
                    if (sendImageFile(session, saveTempImage(bytes))) {
                        log.info("🚀 图片已成功投递给 QQ 协议端（file:// 直发）！");
                        return true;
                    }
                    String base64Img = java.util.Base64.getEncoder().encodeToString(bytes);
                    sendMessage(session, "[CQ:image,file=base64://" + base64Img + "]");
                    log.info("🚀 图片已成功投递给 QQ 协议端！");
                    return true;
                } else {
                    log.warn("❌ 下载图片失败，HTTP 状态码: {}", response.code());
                }
            }
        } catch (Exception e) {
            log.error("❌ 下载网络图片时发生异常: {}", e.getMessage());
        }
        return false;
    }

    private boolean sendMessage(ChatSession session, String message) {
        if (session.isGroup()) {
            return sender.sendGroup(session.getGroupId(), message);
        } else {
            return sender.sendPrivate(session.getUserId(), message);
        }
    }

    private void sendImage(ChatSession session, File image) {
        if (image == null || !image.exists()) {
            log.warn("图片文件不存在，跳过发送: {}", image);
            return;
        }
        // napcatFileProtocol 快速路径（2026-11-05）：文件已在盘上，直接给 NapCat file:// URI
        if (bot.isNapcatFileProtocol()) {
            sendMessage(session, "[CQ:image,file=" + image.toURI() + "]");
            return;
        }
        try {
            byte[] fileContent = java.nio.file.Files.readAllBytes(image.toPath());
            sendImageBytes(session, fileContent);
        } catch (Exception e) {
            log.error("图片转 Base64 失败", e);
        }
    }

    /** 直接把图片二进制以 base64 CQ 码发出 */
    private void sendImageBytes(ChatSession session, byte[] image) {
        try {
            if (image == null || image.length == 0) {
                return;
            }
            String base64Img = java.util.Base64.getEncoder().encodeToString(image);
            sendMessage(session, "[CQ:image,file=base64://" + base64Img + "]");
        } catch (Exception e) {
            log.error("图片发送失败", e);
        }
    }

    /**
     * file:// 快速路径（2026-11-05）：napcatFileProtocol 开启且文件已落盘时直发 file:// CQ，
     * 免掉 byte[]→base64→JSON 的 3~4 倍瞬时内存拷贝。未开启/无路径/投递失败返回 false，
     * 调用方回退 base64 老路。
     * <p>
     * 🚨 URI 必须手拼 {@code file:///D:/...}（三斜杠）且用 canonicalPath 消掉 /./ 段：
     * {@link File#toURI} 产出 {@code file:/D:/...}（单斜杠），NapCat 解析不了会静默丢弃
     * （2026-11-06 实锤：图/语音全部"发送成功"但用户啥也收不到）。
     */
    private boolean sendImageFile(ChatSession session, String filePath) {
        if (!bot.isNapcatFileProtocol() || filePath == null) return false;
        String uri = com.zh.client.QQMessageSender.toNapcatFileUri(filePath);
        if (uri == null) return false;
        String cq = "[CQ:image,file=" + uri + "]";
        boolean sent = session.isGroup()
                ? sender.sendGroup(session.getGroupId(), cq)
                : sender.sendPrivate(session.getUserId(), cq);
        if (sent) log.info("🖼️ 图片走 file:// 直发（免 base64 拷贝）: {}", uri);
        return sent;
    }

    /** 网络图临时落盘（file:// 直发用）；失败返回 null（调用方回退 base64） */
    private String saveTempImage(byte[] bytes) {
        try {
            File dir = new File(bot.getImageDir(), "tmp");
            if (!dir.exists() && !dir.mkdirs()) return null;
            File out = new File(dir, "web_" + System.currentTimeMillis() + ".jpg");
            java.nio.file.Files.write(out.toPath(), bytes);
            return out.getAbsolutePath();
        } catch (Exception e) {
            log.warn("图片临时落盘失败（回退 base64）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 语音情绪三级回退（PLAN §5.5）：① 回复内情绪标签 ② mood_today ③ 回落 daily。
     * 读取状态失败不影响发送，直接回落 daily（预设 1.0/1.0）。
     */
    private String resolveVoiceEmotion(ChatSession session, String tagEmotion) {
        if (tagEmotion != null && !tagEmotion.isBlank()) {
            return tagEmotion;
        }
        try {
            // S4：只读快照，handler 不再依赖 agent 层服务
            com.zh.state.StateSnapshot state = stateManager.snapshot(session.getUserId());
            if (state.getMoodToday() != null && !state.getMoodToday().isBlank()) {
                return state.getMoodToday();
            }
        } catch (Exception e) {
            log.debug("🎙️ 读取心情失败，语音情绪回落 daily: {}", e.getMessage());
        }
        return com.zh.tts.PresetMapping.DEFAULT_EMOTION;
    }

    /**
     * 把一段文本合成语音并发送（一轮里可能被调用多次：模型加几个 [voice] 就发几条）。
     * <p>
     * 本方法会阻塞到发送完成，<b>由调用方通过 {@link #chainSend} 交给 mediaExecutor 排队执行</b>，
     * 以保证多段语音/文字之间的先后顺序。
     *
     * @param voiceMarked 本轮"历史已标记为语音"的共享标记，保证一轮只写一次 Redis
     */
    private boolean sendVoice(ChatSession session, String text, com.zh.tts.TtsParam ttsParam, String emotion,
                           java.util.concurrent.atomic.AtomicBoolean voiceMarked) {
        try {
            // P5：语音参数（模型显式值 > 情绪预设）+ 情绪一起透传给引擎
            String path = aiService.generateVoice(text, ttsParam, emotion);
            if (path == null) {
                return sendMessage(session, text);
            }
            java.io.File audioFile = new java.io.File(path);
            if (!audioFile.exists()) {
                return sendMessage(session, text);
            }
            boolean sent;
            String fileUri = bot.isNapcatFileProtocol()
                    ? com.zh.client.QQMessageSender.toNapcatFileUri(path) : null;
            if (fileUri != null) {
                // file:// 快速路径（2026-11-05）：音频已在盘上，直接给 URI，免 base64 拷贝。
                // 注意不能立刻删文件：NapCat 收到 WS 帧后才异步读文件，立即删会读空。
                // 文件留给启动清扫（audioDir 下 >24h 的旧文件），不占发送路径内存。
                sent = session.isGroup()
                        ? sender.sendGroupRecordFile(session.getGroupId(), path)
                        : sender.sendPrivateRecordFile(session.getUserId(), path);
                if (!sent) {
                    // 连接不可用等硬失败：降级发文字，别让用户什么都收不到
                    return sendMessage(session, text);
                }
            } else {
                byte[] audioBytes = java.nio.file.Files.readAllBytes(audioFile.toPath());
                String base64Voice = java.util.Base64.getEncoder().encodeToString(audioBytes);

                // 🚨 语音必须走「消息段数组」：CQ 字符串形态 [CQ:record,file=base64://...]
                // 会被 NapCat 回 retcode 1200「文件消息缺少参数」，改为数组段才能转 silk 发出
                sent = session.isGroup()
                        ? sender.sendGroupRecord(session.getGroupId(), base64Voice)
                        : sender.sendPrivateRecord(session.getUserId(), base64Voice);
                audioFile.delete();
            }

            if (sent) {
                // 让模型"知道自己这句是语音说的"：在 Redis 历史最后一条 assistant 前面打 [语音] 标记，
                // 下一轮 system prompt 里能读到，避免它嘴上一套、下轮又否认发过语音
                if (voiceMarked.compareAndSet(false, true)) {
                    markHistoryAsVoice(session);
                }
                return true;
            } else {
                // 连接不可用等硬失败：降级发文字，别让用户什么都收不到
                return sendMessage(session, text);
            }
        } catch (Exception e) {
            log.warn("🎙️ 语音发送异常，降级纯文本: {}", e.getMessage());
            return sendMessage(session, text);
        }
    }

    /**
     * 配图任务入队：若本轮还有语音没发完，就排在语音之后。
     * <p>
     * 不这样做的话，本地 TTS 要跑 3~12 秒，而图片发送只要几百毫秒，
     * 用户会先收到图片、再收到语音，顺序看起来很怪。
     */
    private void submitAfterVoice(java.util.concurrent.CompletableFuture<Void> voiceChain, Runnable task) {
        if (voiceChain == null) {
            mediaExecutor.submit(task);
        } else {
            chainSend(voiceChain, task);
        }
    }

    /**
     * 把一段发送任务串到上一条任务之后（都在 mediaExecutor 上跑），保证分段顺序。
     *
     * @param prev 上一条任务的完成信号；null 表示从空闲开始
     */
    private java.util.concurrent.CompletableFuture<Void> chainSend(
            java.util.concurrent.CompletableFuture<Void> prev, Runnable task) {
        java.util.concurrent.CompletableFuture<Void> base = prev == null
                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                : prev;
        return base.thenRunAsync(task, mediaExecutor).exceptionally(ex -> {
            log.warn("🎙️ 分段发送任务异常（已忽略）: {}", ex.getMessage());
            return null;
        });
    }

    /**
     * 给本轮的 assistant 历史记录打上"语音"标记（2026-11-02）。
     * <p>
     * 目的：让模型下一轮能"知道自己那句话是用语音发的"，避免出现
     * 「上一条刚发过语音，下一条却矢口否认 / 又重复说一遍」的割裂感。
     * 标记失败不影响发送，只记 debug。
     */
    private void markHistoryAsVoice(ChatSession session) {
        try {
            historyStore.markLastAssistantAsVoice(com.zh.state.HistoryStore.sessionKeyOf(
                    session.getUserId(), session.isGroup(), session.getGroupId()));
        } catch (Exception e) {
            log.debug("🎙️ 语音历史标记失败（不影响发送）: {}", e.getMessage());
        }
    }

    /**
     * 自拍生图统一入口（2026-11-05 youyou_3d 接入）：imageSelfie3dEnabled=true 走
     * selfie_3d.json + composeSelfie3D 配方（youyou_3d LoRA @0.7、无 chibi、结构化头饰、
     * 压精灵耳负面词），false 维持 v3 2D 现役配方。表情包不走此开关（3D 大脸特写必崩）。
     */
    private byte[] generateSelfie(String scene, String emotion) {
        if (bot.isImageSelfie3dEnabled()) {
            return imageGenClient.generate("selfie_3d.json",
                    com.zh.image.ImagePrompts.composeSelfie3D(scene, emotion));
        }
        return imageGenClient.generate("selfie.json",
                com.zh.image.ImagePrompts.composeSelfie(scene, emotion));
    }

    private File findSelfie() {
        File dir = new File(bot.getImageDir(), "selfie");
        if (dir.exists() && dir.isDirectory()) {
            File[] files = dir.listFiles((d, name) -> name.toLowerCase().endsWith(".jpg") || name.toLowerCase().endsWith(".png") || name.toLowerCase().endsWith(".gif"));
            if (files != null && files.length > 0) return files[random.nextInt(files.length)];
        }
        return null;
    }


    private boolean isRequestingPhoto(String rawMessage) {
        // 关键词可配（bot-config.json selfieRequestKeywords，逗号分隔）
        for (String k : bot.getSelfieRequestKeywords().split("[,，]")) {
            k = k.trim();
            if (!k.isEmpty() && rawMessage.contains(k)) return true;
        }
        return false;
    }

    private String extractImageUrl(String rawMessage) {
        Matcher m = CQ_URL_PATTERN.matcher(rawMessage);
        if (m.find()) {
            return m.group(1).replace("&#44;", ",").replace("&amp;", "&");
        }
        return null;
    }

    private void overwriteMemory(long userId, String clean) {
        historyStore.overwriteLastAssistant(
                com.zh.state.HistoryStore.sessionKeyOf(userId, false, 0L), clean + " [已附上自拍]");
    }
}