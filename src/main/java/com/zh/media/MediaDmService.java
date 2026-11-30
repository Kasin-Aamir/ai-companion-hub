package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 抖音私信处理（P1）：media-agent 轮询到新私信 → 这里走幽幽对话管线 → 动作下发回复。
 * <p>
 * 与微信渠道（WeChatService.dispatch）同款规矩：
 * <ul>
 *   <li><b>许可名单</b>：只回 mediaMasterDouyinId（主人抖音号，bot-config.json 可配）；
 *       留空=只记日志不回复（防陌生人调戏/防封号，必须主人显式开启）；</li>
 *   <li><b>去重</b>：agent 偶发重推同一 msgId，靠 ConcurrentHashMap 短期记忆；</li>
 *   <li><b>不回复自己</b>：agent 发出的消息不会被上报（agent 侧过滤），双保险；</li>
 *   <li>聊天是回复不是主动消息，<b>不过日上限</b>；重活（LLM）在单线程池做，WS 线程只投递。</li>
 * </ul>
 * 降级死命令：任何异常只记 warn 后丢弃，绝不抛回 WS 线程。
 */
@Slf4j
@Service
public class MediaDmService {

    private final QQBotProperties bot;
    private final com.zh.agent.service.AIService aiService;
    private final MediaPushService pushService;
    private final com.zh.task.ProactiveGate proactiveGate;
    private final MediaWatchService watchService;

    /** 近期处理过的 msgId（去重；agent 侧重推/面板重复渲染） */
    private final Set<String> seenMsgIds = ConcurrentHashMap.newKeySet();

    private final ExecutorService dmExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "media-dm");
        t.setDaemon(true);
        return t;
    });

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        dmExecutor.shutdownNow();
    }

    public MediaDmService(QQBotProperties bot,
                          com.zh.agent.service.AIService aiService,
                          MediaPushService pushService,
                          com.zh.task.ProactiveGate proactiveGate,
                          MediaWatchService watchService) {
        this.bot = bot;
        this.aiService = aiService;
        this.pushService = pushService;
        this.proactiveGate = proactiveGate;
        this.watchService = watchService;
    }

    /** MediaWebSocketHandler 收到 dm_message 时投递到这里，只做入队 */
    public void handleDm(String platform, String senderId, String senderName, String text, String msgId) {
        if (!bot.isMediaEnabled()) return;
        dmExecutor.submit(() -> doHandle(platform, senderId, senderName, text, msgId));
    }

    private void doHandle(String platform, String senderId, String senderName, String text, String msgId) {
        try {
            // 去重（msgId 缺失时跳过去重，靠后续许可名单兜底）
            if (msgId != null && !msgId.isBlank() && !seenMsgIds.add(msgId)) {
                return;
            }
            if (seenMsgIds.size() > 2000) { // 防无限增长
                seenMsgIds.clear();
            }

            // 许可名单（安全红线：绝不回陌生人）：白名单优先，回退到单主人号，都空=只记日志
            Set<String> allow = allowedSenders();
            if (allow.isEmpty()) {
                log.info("💬 收到抖音私信（{}）from={}({}) 内容={}，白名单未配置，不回复",
                        platform, senderName, senderId, abbreviate(text));
                return;
            }
            if (!allow.contains(senderId)) {
                log.info("💬 抖音私信来自白名单之外（{}({})），已忽略", senderName, senderId);
                return;
            }

            log.info("💬 收到主人抖音私信：{}", abbreviate(text));

            // P3 私信点单评论（先判评论——更具体，避免被分享意图吃掉）。
            // 不发"好呀我去转一圈"类确认话术（2026-11-06 主人反馈）——直接做，做完自然有下文
            if (looksLikeCommentRequest(text)) {
                watchService.commentOnRequest(platform);
                log.info("💬 私信点单评论：intent 命中，已下发");
                return;
            }

            // P1-6 私信点单分享：主人明确要视频时走真卡片链路（agent 分享推荐流当前视频），
            // 不让 AI 干嘴炮。口头指定=额度超限放行（MediaWatchService 计数照记）。
            if (looksLikeShareRequest(text)) {
                watchService.shareOnRequest(platform);
                log.info("💬 私信点单分享：intent 命中，卡片已下发");
                return;
            }

            long userId = MediaIds.toLong(senderId);
            if (userId == 0L) {
                return;
            }
            // 疲劳度/活跃锁与 QQ/微信同源记账（内部吞异常）
            proactiveGate.markUserActive(userId);

            com.zh.agent.component.ReplyResult reply =
                    aiService.getAIReply(userId, text, false, 0L, "CHAT");
            // 抖音私信只能发纯文本：[voice]/[meme]/[img] 等标签必须剥掉（与微信渠道 toPlainText 同理）
            String replyText = reply == null ? ""
                    : new com.zh.handler.ReplyTagParser().parse(reply.text()).displayText().trim();
            if (replyText == null || replyText.isBlank()) {
                log.info("💬 抖音私信 AI 回复为空，跳过发送");
                return;
            }
            pushService.sendDm(senderId, senderName, replyText);
            log.info("💬 抖音私信回复已下发 agent：{}", abbreviate(replyText));
        } catch (Exception e) {
            log.warn("💬 抖音私信处理异常（静默降级）: {}", e.getMessage());
        }
    }

    /**
     * 许可发送者集合（安全红线）：mediaDmWhitelist（逗号分隔）优先；
     * 空 = 只回 mediaMasterDouyinId；两者都空 = 空集（只记日志不回复）。
     */
    private Set<String> allowedSenders() {
        String wl = bot.getMediaDmWhitelist();
        if (wl != null && !wl.isBlank()) {
            Set<String> set = new java.util.HashSet<>();
            for (String id : wl.split("[,，]")) {
                if (!id.isBlank()) set.add(id.trim());
            }
            return set;
        }
        String master = bot.getMediaMasterDouyinId();
        return master == null || master.isBlank() ? Set.of() : Set.of(master);
    }

    /**
     * 评论意图匹配（纯逻辑，配单测）：命中"评论一下/写个评论/去评论区/帮我评论"类短语。
     * 评论是公开行为、误报代价高，所以比分享意图收得更紧（必须出现"评论"字样+祈使组合）。
     */
    static boolean looksLikeCommentRequest(String t) {
        if (t == null || t.isBlank()) return false;
        return t.matches(".*(评论一下|(写|发|留|来)个?评论|去评论区|帮[^。！？]{0,6}评论|给[^。！？]{0,6}(视频|他|她|它)评论|评论区[^。！？]{0,4}(冒泡|说|留)).*");
    }

    /**
     * 分享意图匹配（纯逻辑，配单测）：命中"分享视频/发个视频/来点视频/视频发我"类短语。
     * 刻意宽松——误报的代价只是多发一张卡片+一句确认，且只有白名单主人能触发（安全红线兜底）。
     */
    static boolean looksLikeShareRequest(String t) {
        if (t == null || t.isBlank()) return false;
        return t.matches(".*(分享[^。！？]{0,10}(视频|卡片)"
                + "|(发|来|给我|想)[^。！？]{0,4}(个|点|条)?(视频|卡片)"
                + "|视频[^。！？]{0,6}(发|分享)(给|我)).*");
    }

    private static String abbreviate(String s) {
        if (s == null) return "";
        return s.length() <= 60 ? s : s.substring(0, 60) + "…";
    }
}
