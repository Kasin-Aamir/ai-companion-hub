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

/**
 * 消息分发中枢：把一条入站事件路由到对应功能并组织回复。
 *
 * <p>所有「先判定、再消费」的分支都集中在这里，命中专用功能就提前返回，未命中才回落给模型，
 * 这样新功能的接入只需在路由表里加一段，不影响对话主链路。
 */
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

    private final ExecutorService mediaExecutor;

    private final OkHttpClient httpClient = new OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            .build();

    private final ConcurrentHashMap<Long, Long> userVersions = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> seenMessageOrder = new ConcurrentLinkedQueue<>();
    private final ConcurrentHashMap<String, Boolean> seenMessageIds = new ConcurrentHashMap<>();
    private static final int MAX_TRACKED_MESSAGES = 5000;

    private static final int MSG_WORKER_THREADS = 4;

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

    private static final long MAX_DOWNLOAD_IMAGE_BYTES = 5L * 1024 * 1024;
    private final ConcurrentHashMap<Long, Long> lastPokeAt = new ConcurrentHashMap<>();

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

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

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
        if (n > 0) log.info("启动清扫：清理过期媒体文件 {} 个（{}）", n, dir);
    }

    public void handle(String message) {
        try {
            executor.submit(() -> processMessage(message));
        } catch (java.util.concurrent.RejectedExecutionException e) {

            String brief = message != null && message.length() > 120
                    ? message.substring(0, 120) + "…" : String.valueOf(message);
            log.warn("消息队列已满（上限 {}），丢弃一条消息: {}", MSG_QUEUE_CAPACITY, brief);
        }
    }

    private static final java.util.Map<String, String> TOUCH_PROMPTS = java.util.Map.of(
            "head_pat", "（系统提示：主人温柔地摸了摸你的头，请给出害羞又享受的反应）",
            "tickle", "（系统提示：主人戳了戳你的肚子挠你痒痒，请给出笑作一团躲开的效果）",
            "leg_poke", "（系统提示：主人戳了戳你的小腿，请给出跳起来瞪他的反应）");

    public void reactToTouch(long userId, String action) {
        if (userId == bot.getBlockedQq()) return;
        if (inPokeCooldown(userId)) return;
        String prompt = TOUCH_PROMPTS.getOrDefault(action == null ? "" : action,
                "（系统提示：对方戳了戳你的头像，请针对这个动作给出反应）");
        com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, prompt, false, 0L, "POKE");
        sendReply(ChatSession.ofPrivate(userId), reply, false);
    }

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

    private boolean inPokeCooldown(long userId) {
        return !cooldownPassed(lastPokeAt, userId, POKE_COOLDOWN_MS);
    }

    private static final int USER_MAP_SOFT_CAP = 5_000;

    private static boolean cooldownPassed(ConcurrentHashMap<Long, Long> map, long key, long cooldownMs) {
        if (map.size() > USER_MAP_SOFT_CAP) {
            map.clear();
        }
        long now = System.currentTimeMillis();
        Long effective = map.merge(key, now,
                (old, incoming) -> incoming - old < cooldownMs ? old : incoming);

        return Long.valueOf(now).equals(effective);
    }

    private static final java.util.regex.Pattern QZONE_CMD =
            java.util.regex.Pattern.compile("^发(个|条)?(说说|动态|朋友圈)");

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

            boolean ok = momentPoster.post(toPost, com.zh.wechat.MomentPoster.VIA_MASTER);
            sender.sendPrivate(userId, ok ? "发好啦，快去看✨" : "呜……那边没发出去，失败了");
            return true;
        }

        sender.sendPrivate(userId, "收到，在发了，稍等哈✨");
        String postText = toPost;
        mediaExecutor.submit(() -> {
            byte[] shot = generateSelfie(null, null);
            boolean ok = qzonePoster.post(postText, shot);
            galleryService.saveGenerated(shot);
            if (ok) {

                qzoneAwareness.onPosted(userId, postText, "主人指令");
            }
            sender.sendPrivate(userId, ok ? "发好啦，快去看✨" : "呜……那边没发出去，失败了");
        });
        return true;
    }

    private static final Pattern REMINDER_CMD = Pattern.compile("提醒我|叫我起床|叫我起来|喊我起床|喊我起来");

    private static final Pattern REMINDER_CANCEL = Pattern.compile("(取消|删掉|撤销|不要|别)[\\s，,]?(那个|之前那个|之前的)?[\\s，,]?(的)?提醒");

    private static final Pattern REMINDER_LIST = Pattern.compile("提醒(列表|清单)|(有哪些|都定了什么|都有什么)提醒");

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

    private static final Pattern TASK_CMD = Pattern.compile("我的成就|成就列表|查看成就|今日任务|看任务|我的任务");

    private boolean handleTaskCommand(ChatSession session, long userId, String rawMessage) {
        if (session.isGroup() || !bot.isGamificationEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (!TASK_CMD.matcher(trimmed).find()) return false;

        java.util.List<String> unlocked = gamificationService.unlockedCodes(userId);
        StringBuilder sb = new StringBuilder("🏆 成就进度 ").append(unlocked.size())
                .append("/").append(com.zh.agent.component.AchievementCatalog.ACHIEVEMENTS.size()).append("：");
        for (com.zh.agent.component.AchievementCatalog.Achievement a : com.zh.agent.component.AchievementCatalog.ACHIEVEMENTS) {
            sb.append(unlocked.contains(a.code()) ? "\n✅ " : "\n▫ ").append(a.icon()).append(a.title()).append("｜").append(a.desc());
        }
        sb.append("\n\n 今日任务（完成各 +").append(com.zh.agent.component.AchievementCatalog.TASK_REWARD).append(" 好感）：");
        java.util.Map<String, Long> progress = gamificationService.todayProgress(userId);
        for (com.zh.agent.component.AchievementCatalog.TaskDef t : com.zh.agent.component.AchievementCatalog.TASKS) {
            long cur = progress.getOrDefault(t.code(), 0L);
            sb.append(cur >= t.target() ? "\n✅ " : "\n▫ ").append(t.icon()).append(t.title())
                    .append("（").append(Math.min(cur, t.target())).append("/").append(t.target()).append("）");
        }
        sender.sendPrivate(userId, sb.toString());
        return true;
    }

    private static final Pattern FORTUNE_CMD = Pattern.compile("今日运势|今天运势|运势签|抽个签");
    private static final Pattern FOOD_CMD = Pattern.compile("吃什么|吃啥|喝什么|喝啥");

    private static final Pattern FOOD_REROLL_CMD = Pattern.compile("^换(一个|个别的?|一家|别的)|再想想|不要这个");
    private static final Pattern DICE_CMD = Pattern.compile("掷骰子|扔骰子|骰子");

    private static final Pattern DICE_SIDES = Pattern.compile("(\\d{1,3})");
    private static final Pattern RPS_CMD = Pattern.compile("石头剪刀布|猜拳");

    private static final Pattern RPS_MOVE = Pattern.compile("石头|剪刀|布");
    private static final Pattern COIN_CMD = Pattern.compile("抛硬币|掷硬币|翻硬币|硬币");
    private static final Pattern CHOOSE_CMD = Pattern.compile("帮我选|选哪个|选啥|怎么选|选一个|选择困难|好纠结");
    private static final Pattern WORDCLOUD_CMD = Pattern.compile("词云|高频词|聊得最多的|我们聊过什么词");

    private static final Pattern CQ_URL_PATTERN = Pattern.compile("url=([^,\\]]+)");

    private static final Pattern IMG_JSON_PATTERN = Pattern.compile("\"img\":\"(.*?)\"");

    private final Random gameRandom = new Random();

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

            int sides = 6;
            java.util.regex.Matcher sm = DICE_SIDES.matcher(trimmed);
            if (sm.find()) sides = Integer.parseInt(sm.group(1));
            int v = com.zh.agent.component.FunGames.rollDice(gameRandom, sides);

            int shown = sides < 2 ? 6 : Math.min(sides, 100);
            sendBySession(session, userId, "🎲 d" + shown + " → 掷出了 " + v + " 点！");
            return true;
        }
        if (RPS_CMD.matcher(trimmed).find()) {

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
            if (options.isEmpty()) return false;
            String pick = com.zh.agent.component.FunGames.choose(options, gameRandom);
            sendBySession(session, userId, "帮你选好了：【" + pick + "】！别纠结了，听我的准没错喵");
            return true;
        }
        if (WORDCLOUD_CMD.matcher(trimmed).find()) {
            java.util.List<com.zh.agent.component.WordCloud.Word> top = wordCloudService.weeklyTop(userId);
            if (top.isEmpty()) return false;
            sendBySession(session, userId, com.zh.agent.component.WordCloud.render(top, com.zh.service.WordCloudService.WINDOW_DAYS));
            return true;
        }

        long[] state = foodPickState.get(userId);
        boolean reroll = state != null && state[0] == today.toEpochDay() && trimmed.length() <= 8
                && FOOD_REROLL_CMD.matcher(trimmed).find();
        if (reroll) {
            int attempt = (int) state[1] + 1;
            String food = com.zh.agent.component.FoodPicker.pick(bot.getFoodList(), userId, today, attempt);
            if (food == null) return false;
            foodPickState.put(userId, new long[]{today.toEpochDay(), attempt});
            sendBySession(session, userId, "那换一个！【" + food + "】，就它了喵");
            return true;
        }
        if (FOOD_CMD.matcher(trimmed).find()) {
            int attempt = attemptOf(userId, today);
            String food = com.zh.agent.component.FoodPicker.pick(bot.getFoodList(), userId, today, attempt);
            if (food == null) return false;

            if (foodPickState.size() > USER_MAP_SOFT_CAP) {
                foodPickState.clear();
            }
            foodPickState.put(userId, new long[]{today.toEpochDay(), attempt});
            sendBySession(session, userId, "今天吃【" + food + "】！就它了，不许反悔喵");
            return true;
        }
        return false;
    }

    private int attemptOf(long userId, java.time.LocalDate today) {
        long[] v = foodPickState.get(userId);
        return (v != null && v[0] == today.toEpochDay()) ? (int) v[1] : 0;
    }

    private static final Pattern FLASHBACK_CMD =
            Pattern.compile("回忆杀|那年今日|一年前的今天|时光机|我们以前聊过什么|以前的我们");

    private static final long FLASHBACK_COOLDOWN_MS = 30_000;
    private final ConcurrentHashMap<Long, Long> lastFlashbackAt = new ConcurrentHashMap<>();

    private boolean flashbackOnCooldown(long userId) {

        return !cooldownPassed(lastFlashbackAt, userId, FLASHBACK_COOLDOWN_MS);
    }

    private final ConcurrentHashMap<Long, long[]> flashbackPickState = new ConcurrentHashMap<>();

    private static final Pattern FLASHBACK_REROLL_CMD = Pattern.compile("再来点|换一批|再翻翻|还有吗");

    private int flashbackAttemptOf(long userId, java.time.LocalDate today) {
        long[] v = flashbackPickState.get(userId);
        return (v != null && v[0] == today.toEpochDay()) ? (int) v[1] : 0;
    }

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

    private static final Pattern FRIENDSHIP_CMD =
            Pattern.compile("认识多久|认识几天|认识多长时间|第一次聊天|第一次说话");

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

    private static final Pattern BLOG_CMD =
            Pattern.compile("最新文章|最新博客|博客更新|^博客$|看看博客|博客里(有|写)(了|啥|什么)?");

    private boolean handleBlogCommand(ChatSession session, long userId, String rawMessage) {
        if (!bot.isBlogInfoEnabled()) return false;
        String trimmed = rawMessage == null ? "" : rawMessage.trim();
        if (!BLOG_CMD.matcher(trimmed).find()) return false;
        java.util.List<com.zh.agent.service.BlogApiClient.PostBrief> posts =
                blogApiClient.fetchLatest(bot.getBlogInfoCount());
        if (posts == null || posts.isEmpty()) return false;
        sendBySession(session, userId, com.zh.agent.service.BlogApiClient.render(bot.getBlogSiteUrl(), posts));
        return true;
    }

    private void sendBySession(ChatSession session, long userId, String text) {
        if (session.isGroup()) sender.sendGroup(session.getGroupId(), text);
        else sender.sendPrivate(userId, text);
    }

    private boolean handleWishCommand(ChatSession session, long userId, String rawMessage, String qqNickname) {
        if (!bot.isBlogWishEnabled()) return false;
        com.zh.agent.service.WishApiClient.WishInput input =
                com.zh.agent.service.WishApiClient.parseInput(rawMessage);
        if (input == null) {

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
                log.warn("许愿墙接口不可用，许愿指令不消费回落 LLM: user={}", userId);
                return false;
            }
        }
        return true;
    }

    private void confirmReplyDelivered(ChatSession session, String fullReply, boolean delivered,
                                       java.util.List<String> deliveredParts, int totalSegments) {
        if (fullReply == null || fullReply.isBlank()) {
            return;
        }
        String key = com.zh.state.HistoryStore.sessionKeyOf(
                session.getUserId(), session.isGroup(), session.getGroupId());
        if (deliveredParts.isEmpty()) {
            if (historyStore.removeLastAssistantIfMatches(key, fullReply)) {
                log.warn("本轮回复未送达（NapCat 不可用？），已回滚上下文: {}", fullReply);
            }
            return;
        }
        if (delivered && deliveredParts.size() < totalSegments) {
            String sent = String.join("，", deliveredParts) + "（后面没发出去）";
            if (historyStore.overwriteLastAssistantIfMatches(key, fullReply, sent)) {
                log.warn("回复只送达 {}/{} 段，已把上下文改成实际发出的内容", deliveredParts.size(), totalSegments);
            }
        }
    }

    private String aiGenerateQzoneContent(String trigger) {
        try {
            return com.zh.qzone.QzoneTexts.normalize(
                    aiService.generateOffline(bot.getMasterQq(), trigger));
        } catch (Exception e) {
            log.warn("说说内容生成失败: {}", e.getMessage());
            return null;
        }
    }

    private final List<ImageSearcher> searchers = Arrays.asList(
            new BaiduSearcher(httpClient)
    );

    private final ConcurrentHashMap<String, Long> replyEpochs = new ConcurrentHashMap<>();

    private String replyKey(ChatSession session) {
        return session.isGroup() ? "g:" + session.getGroupId() : "p:" + session.getUserId();
    }

    private long bumpReplyEpoch(ChatSession session) {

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

            proactiveGate.markUserActive(userId);

            petPushService.onMessage(userId, nickname, isGroupMsg, userText);

            if (handleQzoneCommand(session, userId, userText)) return;

            if (handleReminderCommand(session, userId, userText)) return;

            if (handleTaskCommand(session, userId, userText)) return;

            if (handleFunCommand(session, userId, userText)) return;

            if (handleFlashbackCommand(session, userId, userText)) return;

            if (handleFriendshipCommand(session, userId, userText)) return;

            if (handleBlogCommand(session, userId, userText)) return;

            if (handleWishCommand(session, userId, userText, nickname)) return;

            boolean wantsPhoto = isRequestingPhoto(userText);

            if (userVersions.size() > 10_000) {
                userVersions.clear();
            }
            long version = userVersions.merge(userId, 1L, Long::sum);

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

            ReplyTagParser.ReplyTags tags = tagParser.parse(reply);

            petPushService.onReply(session.getUserId(), tags.displayText());
            String searchKeyword = tags.searchKeyword();
            boolean hasSelfie = tags.selfie();
            String emotion = tags.emotion();

            String cleanText = tags.cleanText();

            List<ReplyTagParser.ReplySegment> segments = tags.segments();

            String voiceEmotion = resolveVoiceEmotion(session, emotion);

            java.util.concurrent.atomic.AtomicBoolean voiceMarked = new java.util.concurrent.atomic.AtomicBoolean(false);

            long epoch = bumpReplyEpoch(session);
            List<String> sentParts = new java.util.ArrayList<>();

            java.util.concurrent.CompletableFuture<Void> voiceChain = null;

            java.util.concurrent.atomic.AtomicBoolean delivered = new java.util.concurrent.atomic.AtomicBoolean(false);
            java.util.List<String> deliveredParts = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
            for (int i = 0; i < segments.size(); i++) {
                if (!isLatestReply(session, epoch)) {
                    log.info("⏹ 会话 {} 来了新消息，放弃剩余分段", replyKey(session));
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

                    voiceChain = chainSend(voiceChain, () -> {
                        if (isLatestReply(session, epoch)) {
                            if (sendMessage(session, part)) {
                                delivered.set(true);
                                deliveredParts.add(part);
                            }
                        } else {
                            log.info("⏹ 语音排队期间来了新消息，丢弃该段文字: {}", part);
                        }
                    });
                }
                sentParts.add(part);
                if (i < segments.size() - 1 && !pauseLikeTyping(session, epoch, part)) {
                    log.info("⏹ 分段发送途中被新消息打断，停止剩余分段");
                    markReplyInterrupted(session, sentParts);
                    return;
                }
            }

            Runnable confirmDelivery = () -> confirmReplyDelivered(session, reply, delivered.get(), deliveredParts, segments.size());
            if (voiceChain == null) {
                confirmDelivery.run();
            } else {
                voiceChain = chainSend(voiceChain, confirmDelivery);
            }

            if (searchKeyword != null) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹ 配图前被新消息打断，跳过配图");
                    return;
                }
                String keyword = searchKeyword;
                submitAfterVoice(voiceChain, () -> sendWebImage(session, keyword));
                return;
            }

            if (hasSelfie && !session.isGroup()) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹ 配图前被新消息打断，跳过配图");
                    return;
                }
                String selfieScene = tags.selfieScene();
                long selfieUserId = session.getUserId();
                String selfieClean = cleanText;
                String selfieEmotion = emotion;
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
                    log.info("实时生图不可用或失败，回退静态库存自拍（降级死命令）");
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
                return;
            }

            if (tags.meme()) {
                if (!pauseBeforeImage(session, epoch)) {
                    log.info("⏹ 配图前被新消息打断，跳过配图");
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
                        log.info("表情包已生成发送");

                        historyStore.appendAssistant(
                                com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                                "（我刚发了一张表情包）");
                    } else {
                        log.info("表情包生成不可用或失败，静默放弃（降级死命令）");
                    }
                };
                submitAfterVoice(voiceChain, sendMeme);
                return;
            }

        } catch (Exception e) {
            log.error("发送回复失败", e);
        }
    }

    private boolean pauseLikeTyping(ChatSession session, long epoch, String sentText) {
        long delay = 600 + random.nextInt(700) + (long) sentText.length() * (45 + random.nextInt(45));
        long deadline = System.currentTimeMillis() + Math.min(delay, 4000);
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

    private void markReplyInterrupted(ChatSession session, List<String> sentParts) {
        try {
            String sent = String.join("，", sentParts);
            String note = sent.isEmpty()
                    ? "（还没来得及开口，就被新消息打断了）"
                    : sent + "（话说到一半，被新消息打断，剩下的没发出去）";
            historyStore.overwriteLastAssistant(
                    com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                    note);
            log.info("已把被打断的回复截断到上下文（实际发出 {} 段）", sentParts.size());
        } catch (Exception e) {
            log.warn("截断被打断回复失败: {}", e.getMessage());
        }
    }

    private void sendWebImage(ChatSession session, String keyword) {

        String cleanKeyword = keyword.trim().replaceAll("\\s+", "");
        if (cleanKeyword.isEmpty()) return;

        log.info("最终发起搜图的关键词: [{}]", cleanKeyword);

        if (trySendImage(session, search360(cleanKeyword), "360")) {
            return;
        }

        for (ImageSearcher searcher : searchers) {
            try {
                List<String> urls = searcher.search(cleanKeyword);
                log.info("{} 返回 {} 个候选", searcher.getName(), urls == null ? 0 : urls.size());
                if (trySendImage(session, urls, searcher.getName())) {

                    historyStore.appendAssistant(
                            com.zh.state.HistoryStore.sessionKeyOf(session.getUserId(), session.isGroup(), session.getGroupId()),
                            "（我刚发了一张网上找的图）");
                    return;
                }
            } catch (Exception e) {
                log.warn("{} 搜图失败: {}", searcher.getName(), e.getMessage());
            }
        }

        log.warn("全网搜图彻底失败，触发静默放弃！");
    }

    private List<String> search360(String cleanKeyword) {
        List<String> candidates = new java.util.ArrayList<>();
        try {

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
            log.error("360搜图异常", e);
        }
        return candidates;
    }

    private boolean trySendImage(ChatSession session, List<String> urls, String source) {
        if (urls == null || urls.isEmpty()) return false;
        int limit = Math.min(urls.size(), 3);
        for (int i = 0; i < limit; i++) {
            String imgUrl = urls.get(i);
            log.info("[{}] 尝试第 {} 张: {}", source, i + 1, imgUrl);
            if (downloadAndSendBase64(session, imgUrl)) {
                return true;
            }
        }
        return false;
    }

    private boolean downloadAndSendBase64(ChatSession session, String imgUrl) {
        try {
            log.info("⬇ 正在下载网络图片...");

            String referer = "";
            try {
                java.net.URI uri = new java.net.URI(imgUrl);
                referer = uri.getScheme() + "://" + uri.getHost();
            } catch (Exception ignored) {
            }

            Request request = new Request.Builder()

                    .url(imgUrl)
                    .addHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36")
                    .addHeader("Referer", referer)
                    .build();

            try (Response response = httpClient.newCall(request).execute()) {
                if (response.isSuccessful() && response.body() != null) {

                    if (response.body().contentLength() > MAX_DOWNLOAD_IMAGE_BYTES) {
                        log.warn("图片超过 5MB，放弃发送");
                        return false;
                    }
                    byte[] bytes = com.zh.util.BoundedStreams.readAtMost(
                            response.body().byteStream(), MAX_DOWNLOAD_IMAGE_BYTES);
                    if (bytes == null) {
                        log.warn("图片超过 5MB，放弃发送");
                        return false;
                    }
                    log.info("图片下载成功，大小: {} KB", bytes.length / 1024);

                    if (sendImageFile(session, saveTempImage(bytes))) {
                        log.info("图片已成功投递给 QQ 协议端（file:// 直发）！");
                        return true;
                    }
                    String base64Img = java.util.Base64.getEncoder().encodeToString(bytes);
                    sendMessage(session, "[CQ:image,file=base64://" + base64Img + "]");
                    log.info("图片已成功投递给 QQ 协议端！");
                    return true;
                } else {
                    log.warn("下载图片失败，HTTP 状态码: {}", response.code());
                }
            }
        } catch (Exception e) {
            log.error("下载网络图片时发生异常: {}", e.getMessage());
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

    private boolean sendImageFile(ChatSession session, String filePath) {
        if (!bot.isNapcatFileProtocol() || filePath == null) return false;
        String uri = com.zh.client.QQMessageSender.toNapcatFileUri(filePath);
        if (uri == null) return false;
        String cq = "[CQ:image,file=" + uri + "]";
        boolean sent = session.isGroup()
                ? sender.sendGroup(session.getGroupId(), cq)
                : sender.sendPrivate(session.getUserId(), cq);
        if (sent) log.info("图片走 file:// 直发（免 base64 拷贝）: {}", uri);
        return sent;
    }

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

    private String resolveVoiceEmotion(ChatSession session, String tagEmotion) {
        if (tagEmotion != null && !tagEmotion.isBlank()) {
            return tagEmotion;
        }
        try {

            com.zh.state.StateSnapshot state = stateManager.snapshot(session.getUserId());
            if (state.getMoodToday() != null && !state.getMoodToday().isBlank()) {
                return state.getMoodToday();
            }
        } catch (Exception e) {
            log.debug("读取心情失败，语音情绪回落 daily: {}", e.getMessage());
        }
        return com.zh.tts.PresetMapping.DEFAULT_EMOTION;
    }

    private boolean sendVoice(ChatSession session, String text, com.zh.tts.TtsParam ttsParam, String emotion,
                           java.util.concurrent.atomic.AtomicBoolean voiceMarked) {
        try {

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

                sent = session.isGroup()
                        ? sender.sendGroupRecordFile(session.getGroupId(), path)
                        : sender.sendPrivateRecordFile(session.getUserId(), path);
                if (!sent) {

                    return sendMessage(session, text);
                }
            } else {
                byte[] audioBytes = java.nio.file.Files.readAllBytes(audioFile.toPath());
                String base64Voice = java.util.Base64.getEncoder().encodeToString(audioBytes);

                sent = session.isGroup()
                        ? sender.sendGroupRecord(session.getGroupId(), base64Voice)
                        : sender.sendPrivateRecord(session.getUserId(), base64Voice);
                audioFile.delete();
            }

            if (sent) {

                if (voiceMarked.compareAndSet(false, true)) {
                    markHistoryAsVoice(session);
                }
                return true;
            } else {

                return sendMessage(session, text);
            }
        } catch (Exception e) {
            log.warn("语音发送异常，降级纯文本: {}", e.getMessage());
            return sendMessage(session, text);
        }
    }

    private void submitAfterVoice(java.util.concurrent.CompletableFuture<Void> voiceChain, Runnable task) {
        if (voiceChain == null) {
            mediaExecutor.submit(task);
        } else {
            chainSend(voiceChain, task);
        }
    }

    private java.util.concurrent.CompletableFuture<Void> chainSend(
            java.util.concurrent.CompletableFuture<Void> prev, Runnable task) {
        java.util.concurrent.CompletableFuture<Void> base = prev == null
                ? java.util.concurrent.CompletableFuture.completedFuture(null)
                : prev;
        return base.thenRunAsync(task, mediaExecutor).exceptionally(ex -> {
            log.warn("分段发送任务异常（已忽略）: {}", ex.getMessage());
            return null;
        });
    }

    private void markHistoryAsVoice(ChatSession session) {
        try {
            historyStore.markLastAssistantAsVoice(com.zh.state.HistoryStore.sessionKeyOf(
                    session.getUserId(), session.isGroup(), session.getGroupId()));
        } catch (Exception e) {
            log.debug("语音历史标记失败（不影响发送）: {}", e.getMessage());
        }
    }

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