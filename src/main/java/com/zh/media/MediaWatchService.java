package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 媒体观看摘要处理：media-agent 上报「幽幽刚刷到什么」→ 走幽幽人格转述 → 私聊发给主人。
 * <p>
 * 复用外部事件通道（EventController）同一套规矩：LLM 转述前先过 {@code ProactiveGate}
 * 日上限（与主动消息共用一个池），发送走 {@code MessageHandler.sendReply}
 * （内部自动拆句/去标签/发语音，此处绝不自己正则过滤、不自己调 sender）。
 * <p>
 * 降级死命令：任何异常只记 warn 后丢弃，绝不抛回 WS 线程、绝不阻塞聊天主流程；
 * mediaEnabled=false 时整体短路。LLM 调用是重活，单独单线程池跑，不占 WS 线程。
 */
@Slf4j
@Service
public class MediaWatchService {

    private final QQBotProperties bot;
    private final com.zh.agent.service.AIService aiService;
    private final com.zh.handler.MessageHandler messageHandler;
    private final com.zh.task.ProactiveGate proactiveGate;
    private final com.zh.agent.service.MemoryService memoryService;
    private final com.zh.state.HistoryStore historyStore;
    private final MediaPushService pushService;
    private final com.zh.pet.PetPushService petPushService;

    /** 上次分享时间戳（毫秒），0=从未分享；间隔与日配额由 MediaQuota 按 bot-config.json 判定 */
    private volatile long lastShareAt = 0;
    /** 当日分享次数 + 日期键（跨天自动清零，P2 额度体系） */
    private volatile int sharedToday = 0;
    private volatile String shareDayKey = "";
    /** P3 评论配额状态（同分享模式：调用方持状态，MediaQuota 纯函数判定） */
    private volatile long lastCommentAt = 0;
    private volatile int commentsToday = 0;
    private volatile String commentDayKey = "";

    /** LLM 转述是重活（秒级），与 PetCallService 同思路：单线程池串行化，WS 线程只投递 */
    private final ExecutorService summaryExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "media-watch-summary");
        t.setDaemon(true);
        return t;
    });

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        summaryExecutor.shutdownNow();
    }

    public MediaWatchService(QQBotProperties bot,
                             com.zh.agent.service.AIService aiService,
                             com.zh.handler.MessageHandler messageHandler,
                             com.zh.task.ProactiveGate proactiveGate,
                             com.zh.agent.service.MemoryService memoryService,
                             com.zh.state.HistoryStore historyStore,
                             MediaPushService pushService,
                             com.zh.pet.PetPushService petPushService) {
        this.bot = bot;
        this.aiService = aiService;
        this.messageHandler = messageHandler;
        this.proactiveGate = proactiveGate;
        this.memoryService = memoryService;
        this.historyStore = historyStore;
        this.pushService = pushService;
        this.petPushService = petPushService;
    }

    /** MediaWebSocketHandler 收到 watch_summary 时投递到这里，只做入队 */
    public void handleWatchSummary(String platform, List<MediaEventCodec.MediaVideo> videos, String note) {
        if (!bot.isMediaEnabled()) return;
        summaryExecutor.submit(() -> doHandle(platform, videos, note));
    }

    /**
     * 主人私信点单分享（P1-6）：**口头指定=额度超限也放行**（2026-11-05 主人定案：
     * 额度耗尽只限制自主操作，主人开口就是授权）；计数照记不洗账。
     * 自主分享（摘要"即时分享候选"路径）仍走硬额度闸，不受本方法影响。
     */
    public boolean shareOnRequest(String platform) {
        long now = System.currentTimeMillis();
        String dayKey = java.time.LocalDate.now().toString();
        if (!com.zh.media.MediaQuota.isSameDay(shareDayKey, dayKey)) {
            sharedToday = 0;
            shareDayKey = dayKey;
        }
        var quota = com.zh.media.MediaQuota.shareAllowed(
                now, lastShareAt, bot.getMediaShareIntervalMinutes(),
                sharedToday, bot.getMediaShareDailyLimit());
        if (!quota.allow()) {
            log.info("📺 点单分享超额度（{}）——主人口头指定，放行", quota.reason());
        }
        lastShareAt = now;
        sharedToday++;
        pushService.sendShareVideo(bot.getMediaMasterDouyinId(), "", "");
        log.info("📺 私信点单：已下发 dm_share_video（{}）", platform);
        return true;
    }

    /**
     * 点单分享收尾（P1-6，2026-11-05 主人要求"分享的应该是她觉得有意思的"）：
     * agent 分享完回执标题/作者 → ①写观看记忆（主人之后问"刚分享的视频"她有的聊）
     * ②AI 按幽幽口吻生成"为什么想分享"的一两句评语下发私信 ③评语写进 chat:history。
     * 不再走分享额度闸（卡片本身的额度在 shareOnRequest 已扣）；失败也记记忆不评语。
     */
    public void handleShareDone(String platform, List<MediaEventCodec.MediaVideo> videos, String note) {
        if (!bot.isMediaEnabled()) return;
        summaryExecutor.submit(() -> doShareDone(platform, videos, note));
    }

    private void doShareDone(String platform, List<MediaEventCodec.MediaVideo> videos, String note) {
        try {
            MediaEventCodec.MediaVideo v = videos == null || videos.isEmpty() ? null : videos.get(0);
            if (v == null) {
                return;
            }
            boolean sent = "sent".equals(note);
            // 记忆：这条她真看过 10s 才分享的，照"真看完"标准写入（P2.5 同约定）
            rememberWatch(platform, v, 1);
            if (!sent) {
                log.info("📺 点单分享卡片未发出（面板失败），只记记忆不评语：《{}》", v.title());
                return;
            }
            // 幽幽评语：保持正常两三句的篇幅（2026-11-06 主人要求：内容别压成一句，
            // 而是"分段发"）——sendDmSegmented 按句拆成多条消息
            String prompt = "你刚刚在抖音看完《" + v.title() + "》（作者：" + v.author()
                    + "），觉得有意思，已经用分享面板把这张视频卡片发给了主人。"
                    + "用你的口吻给主人发两三句短句，说说你为什么想让他看这个，或者想跟他聊点什么。"
                    + "每句都简短口语化，不要复述视频标题原文，不要任何表情/语音/图片标签。";
            com.zh.agent.component.ReplyResult ai =
                    aiService.generateProactiveMessage(bot.getMasterQq(), prompt);
            String text = ai == null || ai.isBlank() ? "" : ai.text();
            text = text == null ? "" : new com.zh.handler.ReplyTagParser().parse(text).displayText().trim();
            if (text.length() > 120) {
                text = text.substring(0, 120);
            }
            if (text.isBlank()) {
                text = "刚刷到的卡片发你啦，快看看～";
            }
            sendDmSegmented(text);
            rememberShareToHistory(text);
            log.info("📺 点单分享评语已下发（{}）：《{}》", platform, v.title());
        } catch (Exception e) {
            log.warn("📺 点单分享收尾失败（跳过）：{}", e.getMessage());
        }
    }

    /**
     * 主人私信点单评论（P3）：口头指定=额度超限也放行（同 shareOnRequest 语义），
     * 计数照记。10 分钟硬间隔保留（防手滑连发两条公开评论）。
     */
    public boolean commentOnRequest(String platform) {
        long now = System.currentTimeMillis();
        String dayKey = java.time.LocalDate.now().toString();
        if (!com.zh.media.MediaQuota.isSameDay(commentDayKey, dayKey)) {
            commentsToday = 0;
            commentDayKey = dayKey;
        }
        var quota = com.zh.media.MediaQuota.commentAllowed(now, lastCommentAt, commentsToday,
                bot.getMediaCommentDailyLimit());
        if (!quota.allow()) {
            log.info("📺 点单评论超额度（{}）——主人口头指定，放行", quota.reason());
        }
        lastCommentAt = now;
        commentsToday++;
        pushService.sendCommentRequest(bot.getMediaMasterDouyinId(), "");
        log.info("📺 私信点单评论：已下发 comment_request（{}）", platform);
        return true;
    }

    /**
     * 点单评论两阶段收尾（P3）：candidate→AI 生成幽幽风一句评语下发发布；
     * done→写记忆+聊天历史（failed→私信告诉主人没发出去，不重试——公开行为宁少勿双发）。
     * 评论额度在 commentOnRequest 只记"请求"，实际发出在 done 记账（失败不占日配额）。
     */
    public void handleCommentEvent(String platform, List<MediaEventCodec.MediaVideo> videos,
                                   String note, String text) {
        if (!bot.isMediaEnabled()) return;
        summaryExecutor.submit(() -> doCommentEvent(platform, videos, note, text));
    }

    private void doCommentEvent(String platform, List<MediaEventCodec.MediaVideo> videos,
                                String note, String text) {
        try {
            MediaEventCodec.MediaVideo v = videos == null || videos.isEmpty() ? null : videos.get(0);
            if (v == null) {
                return;
            }
            if ("candidate".equals(note)) {
                String prompt = "你刚刚在抖音看完《" + v.title() + "》（作者：" + v.author()
                        + "），主人让你去评论区留言。用你的口吻写一句轻松友善的评论，就一句话，"
                        + "说点真心感受或好奇的提问都行。不要复述标题原文，不要话题标签，"
                        + "不要任何表情/语音/图片标签，别碰争议话题，就一句普通人会说的话。";
                com.zh.agent.component.ReplyResult ai =
                        aiService.generateProactiveMessage(bot.getMasterQq(), prompt);
                String comment = ai == null || ai.isBlank() ? "" : ai.text();
                comment = comment == null ? ""
                        : new com.zh.handler.ReplyTagParser().parse(comment).displayText().trim();
                // 评论是公开+留痕行为：长度钳到 60 字以内，空白回退=放弃本次
                if (comment.length() > 60) {
                    comment = comment.substring(0, 60);
                }
                if (comment.isBlank()) {
                    log.info("📺 评论 AI 生成失败，本次放弃：《{}》", v.title());
                    pushService.sendDm(bot.getMediaMasterDouyinId(), "", "评论想好词了但没憋出来，下次一定");
                    return;
                }
                pushService.sendCommentSend(bot.getMediaMasterDouyinId(), "", comment);
                log.info("📺 评论候选（{}）《{}》→ 评语已下发发布：{}", platform, v.title(), comment);
                return;
            }
            // done / failed
            boolean ok = "done".equals(note);
            if (ok) {
                commentsToday++;
                lastCommentAt = System.currentTimeMillis();
                rememberComment(platform, v, text);
                rememberCommentToHistory(text);
                log.info("📺 评论已发布并记账（{}）：{}", platform, text);
            } else {
                pushService.sendDm(bot.getMediaMasterDouyinId(), "",
                        "评论区刚才没打开成功，评论先欠着，晚点你想听我再说～");
                log.info("📺 评论发布失败，已私信告知主人（{}）：《{}》", platform, v.title());
            }
        } catch (Exception e) {
            log.warn("📺 点单评论收尾失败（跳过）：{}", e.getMessage());
        }
    }

    /** 评论记忆：主人之后翻评论区/聊起这条视频她有据可查 */
    private void rememberComment(String platform, MediaEventCodec.MediaVideo v, String comment) {
        try {
            String content = "幽幽在" + platform + "看完《" + v.title() + "》"
                    + (v.author().isBlank() ? "" : "（作者：" + v.author() + "）")
                    + "后评论了一句：" + comment;
            com.zh.entity.MemoryItem item = new com.zh.entity.MemoryItem();
            item.setType(com.zh.entity.BotMemory.TYPE_EVENT);
            item.setContent(content);
            item.setTags(java.util.List.of("刷视频", "评论", platform));
            item.setImportance(1);
            boolean ok = memoryService.saveMemory(bot.getMasterQq(), item);
            log.info("📺 评论记忆{}", ok ? "已写入" : "跳过");
        } catch (Exception e) {
            log.warn("📺 评论记忆写入失败: {}", e.getMessage());
        }
    }

    /** 评论进聊天历史（同 rememberShareToHistory 约定：不然"你刚评论了啥"失忆） */
    private void rememberCommentToHistory(String comment) {
        if (comment == null || comment.isBlank()) return;
        try {
            String key = com.zh.state.HistoryStore.sessionKeyOf(bot.getMasterQq(), false, 0);
            var messages = new java.util.ArrayList<>(historyStore.read(key));
            messages.add(java.util.Map.of("role", "assistant", "content", comment));
            historyStore.trimToCapacity(messages);
            historyStore.save(key, messages);
            log.info("📺 评论内容已同步进对话历史");
        } catch (Exception e) {
            log.warn("📺 评论历史同步失败（不影响已发布内容）: {}", e.getMessage());
        }
    }

    /**
     * 抖音私信分段发（2026-11-06 主人要求）：按句切分、单段 ≤40 字、最多 4 段，
     * 逐段下发（agent 动作队列串行打字，节奏自然像人连着发几条）。
     */
    private void sendDmSegmented(String text) {
        if (text == null || text.isBlank()) return;
        StringBuilder cur = new StringBuilder();
        int sent = 0;
        for (String p : text.split("(?<=[。！？~!?\\n])")) {
            if (p.isBlank()) continue;
            if (cur.length() + p.length() > 40 && cur.length() > 0) {
                pushService.sendDm(bot.getMediaMasterDouyinId(), "", cur.toString().trim());
                if (++sent >= 4) return;
                cur.setLength(0);
            }
            cur.append(p);
        }
        if (cur.length() > 0 && sent < 4) {
            pushService.sendDm(bot.getMediaMasterDouyinId(), "", cur.toString().trim());
        }
    }

    private void doHandle(String platform, List<MediaEventCodec.MediaVideo> videos, String note) {
        try {
            // 分享闸门（P0 实测被主人投诉刷屏）：只有真看完（≥60% 播放进度）才值得开口。
            // 时长未知（durationSec=0）时看观看秒数兜底。
            MediaEventCodec.MediaVideo picked = pickShareWorthy(videos);

            // P2.5 记忆瘦身：只把"真看完"的那条写进记忆库——垃圾视频标题不进记忆，
            // 之后主人聊起来召回的也是她真看过想说的内容（主人 2026-11-04 明确要求）
            rememberWatch(platform, picked, videos.size());

            // P4 桌宠联动：幽幽在刷什么第一时间告诉桌宠（放在分享闸门前——
            // 桌宠的"一起看"反应不占分享配额，也不被 30 分钟间隔拦住）
            try {
                petPushService.onMediaWatch(platform, videos.size(),
                        videos.isEmpty() ? "" : videos.get(0).title());
            } catch (Exception pe) {
                log.warn("📺 桌宠观看动态推送失败（不影响主流程）: {}", pe.getMessage());
            }

            if (picked == null) {
                log.info("📺 本批没有看完的视频，不分享也不记记忆（{} 条）", videos.size());
                return;
            }
            // 频率上限：日配额 + 最小间隔（P2 额度体系，bot-config.json 可配热更）。
            // ⚠️「即时分享候选」也不得绕过本闸（2026-11-04 真机事故：绕过后每条短视频都
            // 触发分享=疯狂刷屏）。urgent 只代表"卡片时序可行"，能不能开口仍由额度闸决定。
            boolean urgent = note != null && note.contains("即时分享候选") && videos.size() == 1;
            long now = System.currentTimeMillis();
            String dayKey = java.time.LocalDate.now().toString();
            if (!com.zh.media.MediaQuota.isSameDay(shareDayKey, dayKey)) {
                sharedToday = 0; // 跨天清零
                shareDayKey = dayKey;
            }
            var quota = com.zh.media.MediaQuota.shareAllowed(
                    now, lastShareAt, bot.getMediaShareIntervalMinutes(),
                    sharedToday, bot.getMediaShareDailyLimit());
            if (!quota.allow()) {
                log.info("📺 分享被额度闸拦下（{}），本批只记记忆不分享（urgent={}）", quota.reason(), urgent);
                return;
            }

            // 摘要转发=幽幽主动分享，与主动消息/外部事件共用日上限池（渠道化锚定：media:*）
            var gate = proactiveGate.checkDailyLimitOnly(bot.getMasterQq(), "media:" + platform);
            if (!gate.allow()) {
                log.info("🚫 媒体摘要被日上限拦下（{}），本次跳过", gate.reason());
                return;
            }

            String triggerPrompt = buildPrompt(platform, picked);
            com.zh.agent.component.ReplyResult aiResult =
                    aiService.generateProactiveMessage(bot.getMasterQq(), triggerPrompt);
            if (aiResult == null || aiResult.isBlank()) {
                aiResult = com.zh.agent.component.ReplyResult.of("主人！我刚刷到一个视频，回头讲给你听～");
            }

            // 与 EventController 同约定：全部扔给 messageHandler.sendReply，它内部拆句/发语音/发图
            messageHandler.sendReply(com.zh.dto.ChatSession.ofPrivate(bot.getMasterQq()), aiResult, false);
            proactiveGate.recordSent(bot.getMasterQq());
            lastShareAt = now;
            sharedToday++;
            log.info("📺 已分享给主人（{}）：《{}》", platform, picked.title());
            rememberShareToHistory(aiResult.text());
            if (urgent) {
                // agent 正原地等卡片动作（20s 窗口）：toName 留空让 agent 用配置里的主人昵称
                pushService.sendShareVideo(bot.getMediaMasterDouyinId(), "", "");
                log.info("📺 已下发 dm_share_video（即时分享候选）");
            }
        } catch (Exception e) {
            log.warn("📺 媒体摘要处理失败，跳过本次：{}", e.getMessage());
        }
    }

    /** 挑"真看完"的视频：播放进度 ≥60%（时长未知时观看 ≥10s 兜底）；没有就返回 null */
    private MediaEventCodec.MediaVideo pickShareWorthy(List<MediaEventCodec.MediaVideo> videos) {
        MediaEventCodec.MediaVideo best = null;
        double bestRatio = 0;
        for (MediaEventCodec.MediaVideo v : videos) {
            double ratio = v.durationSec() > 0
                    ? (double) v.watchedSec() / v.durationSec()
                    : (v.watchedSec() >= 10 ? 1.0 : 0);
            if (ratio >= 0.6 && ratio > bestRatio) {
                best = v;
                bestRatio = ratio;
            }
        }
        return best;
    }

    /**
     * 把分享内容同步进对话历史（P0 实测"失忆"根因）：主动分享走 generateProactiveMessage
     * 不落历史，主人接着问"你刚看啥了"模型看不见这段经历。写一条 assistant=她说出的话，
     * 下次 getAIReply 的上下文里自然衔接。
     */
    private void rememberShareToHistory(String shareText) {
        if (shareText == null || shareText.isBlank()) return;
        try {
            String key = com.zh.state.HistoryStore.sessionKeyOf(bot.getMasterQq(), false, 0);
            var messages = new java.util.ArrayList<>(historyStore.read(key));
            messages.add(java.util.Map.of("role", "assistant", "content", shareText));
            historyStore.trimToCapacity(messages);
            historyStore.save(key, messages);
            log.info("📺 分享内容已同步进对话历史");
        } catch (Exception e) {
            log.warn("📺 分享历史同步失败（不影响已发送内容）: {}", e.getMessage());
        }
    }

    /**
     * 写一条记忆（学 QzoneAwareness.onPosted）：不写的话主人接着聊时她完全没有
     * "我刚刷过视频"的经历（P0 实测被主人抓包"怎么一点记忆都没有"）。
     * P2.5 起**只记真看完的那条**（picked=null 时整批不写）——垃圾视频标题不进记忆库。
     * 正文带标题关键词，之后主人提到对应视频能召回。
     */
    private void rememberWatch(String platform, MediaEventCodec.MediaVideo picked, int total) {
        try {
            if (picked == null) {
                log.info("📺 本批 {} 条没有真看完的，不写记忆", total);
                return;
            }
            int ratio = picked.durationSec() > 0
                    ? Math.min(100, picked.watchedSec() * 100 / picked.durationSec()) : 0;
            String content = "幽幽在" + platform + "上看完了《" + picked.title() + "》"
                    + (picked.author().isBlank() ? "" : "（作者：" + picked.author() + "）")
                    + "，看到了 " + ratio + "%（本轮共刷过 " + total + " 条）";
            com.zh.entity.MemoryItem item = new com.zh.entity.MemoryItem();
            item.setType(com.zh.entity.BotMemory.TYPE_EVENT);
            item.setContent(content);
            item.setTags(java.util.List.of("刷视频", platform));
            item.setImportance(1);
            boolean ok = memoryService.saveMemory(bot.getMasterQq(), item);
            log.info("📺 刷视频记忆{}（{}：《{}》{}%）", ok ? "已写入" : "跳过", platform,
                    picked.title(), ratio);
        } catch (Exception e) {
            log.warn("📺 刷视频记忆写入失败（不影响已发送内容）: {}", e.getMessage());
        }
    }

    private String buildPrompt(String platform, MediaEventCodec.MediaVideo picked) {
        int ratio = picked.durationSec() > 0
                ? Math.min(100, picked.watchedSec() * 100 / picked.durationSec()) : 0;
        StringBuilder sb = new StringBuilder();
        sb.append("（系统提示：你刚刚在").append(platform).append("上看完了一个视频，想分享给主人。\n");
        sb.append("《").append(picked.title()).append("》");
        if (!picked.author().isBlank()) sb.append("（作者：").append(picked.author()).append("）");
        if (!picked.caption().isBlank()) sb.append(" 文案：").append(picked.caption());
        sb.append("，你看完了").append(ratio).append("%。\n");
        sb.append("用你平时的语气跟主人分享，注意：两三句话就说完（像真人随手转发时配的那句话），")
                .append("别复述视频内容清单，别每条都用感叹号。）");
        return sb.toString();
    }
}
