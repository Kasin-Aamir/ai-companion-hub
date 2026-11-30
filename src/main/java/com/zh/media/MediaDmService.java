package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 媒体私信的处理。
 *
 * <p>用已处理消息集合去重，是因为协议端可能重投同一事件；
 * 单线程执行保证同一用户的消息按序处理，避免回复错位。
 */
@Slf4j
@Service
public class MediaDmService {

    private final QQBotProperties bot;
    private final com.zh.agent.service.AIService aiService;
    private final MediaPushService pushService;
    private final com.zh.task.ProactiveGate proactiveGate;
    private final MediaWatchService watchService;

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

    public void handleDm(String platform, String senderId, String senderName, String text, String msgId) {
        if (!bot.isMediaEnabled()) return;
        dmExecutor.submit(() -> doHandle(platform, senderId, senderName, text, msgId));
    }

    private void doHandle(String platform, String senderId, String senderName, String text, String msgId) {
        try {

            if (msgId != null && !msgId.isBlank() && !seenMsgIds.add(msgId)) {
                return;
            }
            if (seenMsgIds.size() > 2000) {
                seenMsgIds.clear();
            }

            Set<String> allow = allowedSenders();
            if (allow.isEmpty()) {
                log.info("收到抖音私信（{}）from={}({}) 内容={}，白名单未配置，不回复",
                        platform, senderName, senderId, abbreviate(text));
                return;
            }
            if (!allow.contains(senderId)) {
                log.info("抖音私信来自白名单之外（{}({})），已忽略", senderName, senderId);
                return;
            }

            log.info("收到主人抖音私信：{}", abbreviate(text));

            if (looksLikeCommentRequest(text)) {
                watchService.commentOnRequest(platform);
                log.info("私信点单评论：intent 命中，已下发");
                return;
            }

            if (looksLikeShareRequest(text)) {
                watchService.shareOnRequest(platform);
                log.info("私信点单分享：intent 命中，卡片已下发");
                return;
            }

            long userId = MediaIds.toLong(senderId);
            if (userId == 0L) {
                return;
            }

            proactiveGate.markUserActive(userId);

            com.zh.agent.component.ReplyResult reply =
                    aiService.getAIReply(userId, text, false, 0L, "CHAT");

            String replyText = reply == null ? ""
                    : new com.zh.handler.ReplyTagParser().parse(reply.text()).displayText().trim();
            if (replyText == null || replyText.isBlank()) {
                log.info("抖音私信 AI 回复为空，跳过发送");
                return;
            }
            pushService.sendDm(senderId, senderName, replyText);
            log.info("抖音私信回复已下发 agent：{}", abbreviate(replyText));
        } catch (Exception e) {
            log.warn("抖音私信处理异常（静默降级）: {}", e.getMessage());
        }
    }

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

    static boolean looksLikeCommentRequest(String t) {
        if (t == null || t.isBlank()) return false;
        return t.matches(".*(评论一下|(写|发|留|来)个?评论|去评论区|帮[^。！？]{0,6}评论|给[^。！？]{0,6}(视频|他|她|它)评论|评论区[^。！？]{0,4}(冒泡|说|留)).*");
    }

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
