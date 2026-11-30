package com.zh.wechat;

import com.zh.agent.service.AIService;
import com.zh.config.QQBotProperties;
import com.zh.dto.ChatSession;
import com.zh.handler.ReplyTagParser;
import com.zh.task.ProactiveGate;
import com.zh.wechat.WeChatMsgParser.WeChatMsg;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 微信消息的业务处理。
 *
 * <p>与 QQ 侧共用对话主链路，仅在收发两端做适配，
 * 这样人设与状态在不同渠道天然一致。
 */
@Slf4j
@Component
public class WeChatService {

    private final WeChatClient client;
    private final AIService aiService;
    private final ProactiveGate proactiveGate;
    private final QQBotProperties bot;
    private final com.zh.wechat.MomentPoster momentPoster;

    private final ReplyTagParser tagParser = new ReplyTagParser();

    private final ExecutorService executor = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "wechat-worker-" + WORKER_SEQ.incrementAndGet());
        t.setDaemon(true);
        return t;
    });
    private static final java.util.concurrent.atomic.AtomicInteger WORKER_SEQ = new java.util.concurrent.atomic.AtomicInteger();

    private static final String[] DEFAULT_KEYWORDS = {"幽幽", "小幽"};
    private static final int MAX_TRACKED = 3000;
    private final ConcurrentLinkedQueue<Long> seenOrder = new ConcurrentLinkedQueue<>();
    private final Set<Long> seenMsgIds = java.util.concurrent.ConcurrentHashMap.newKeySet();

    public WeChatService(WeChatClient client, AIService aiService, ProactiveGate proactiveGate,
                         QQBotProperties bot, com.zh.wechat.MomentPoster momentPoster) {
        this.client = client;
        this.aiService = aiService;
        this.proactiveGate = proactiveGate;
        this.bot = bot;
        this.momentPoster = momentPoster;
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    public void onWsMessage(String raw) {
        try {
            List<WeChatMsg> msgs = newParser().parse(raw);
            if (msgs.isEmpty()) {
                return;
            }
            for (WeChatMsg msg : msgs) {
                learnSelfWxid(msg);
                if (msg.isGroup()) {
                    log.info("收到微信群聊 room={} sender={} 内容={}", msg.fromWxid(), msg.senderWxid(),
                            abbreviate(msg.content()));
                } else {
                    log.info("收到微信私聊 from={} (to={}) 内容={}", msg.fromWxid(), msg.toWxid(),
                            abbreviate(msg.content()));
                }
                dispatch(msg);
            }
        } catch (Exception e) {
            log.warn("WS 消息解析异常（静默降级）: {}", e.getMessage());
        }
    }

    private void dispatch(WeChatMsg msg) {
        executor.submit(() -> {
            try {

                if (msg.msgId() != 0 && !track(msg.msgId())) {
                    return;
                }

                if (handleMomentCommand(msg)) {
                    return;
                }

                long userId = WeChatIds.toLong(msg.senderWxid());
                long groupId = msg.isGroup() ? WeChatIds.toLong(msg.fromWxid()) : 0L;
                if (userId == 0L) {
                    return;
                }
                ChatSession session = msg.isGroup() ? ChatSession.ofGroup(groupId, userId)
                        : ChatSession.ofPrivate(userId);

                proactiveGate.markUserActive(userId);

                com.zh.agent.component.ReplyResult reply =
                        aiService.getAIReply(userId, msg.content(), msg.isGroup(), groupId, "CHAT");
                String text = toPlainText(reply);
                if (text.isBlank()) {
                    log.info("微信 AI 回复为空，跳过发送（from={}）", msg.fromWxid());
                    return;
                }
                client.sendText(msg.fromWxid(), text);
            } catch (Exception e) {
                log.warn("微信消息处理异常（静默降级）: {}", e.getMessage());
            }
        });
    }

    private boolean handleMomentCommand(WeChatMsg msg) {
        if (msg.isGroup()) {
            return false;
        }
        String masterWxid = bot.getWechatMasterWxid();
        if (masterWxid.isBlank() || !masterWxid.equals(msg.fromWxid())) {
            return false;
        }
        String trimmed = msg.content() == null ? "" : msg.content().trim();
        if (!trimmed.matches("^发(个|条)?朋友圈.*")) {
            return false;
        }
        String content = trimmed.replaceFirst("^发(个|条)?朋友圈[，,：:\\s]*", "").trim();
        if (!bot.isWechatEnabled()) {
            client.sendText(msg.fromWxid(), "微信朋友圈功能还没打开呢");
            return true;
        }
        if (content.isEmpty()) {

            try {
                content = com.zh.qzone.QzoneTexts.normalize(aiService.generateProactiveMessage(
                        bot.getMasterQq(),
                        "（系统提示：主人让你自己发一条微信朋友圈。直接输出朋友圈正文：第一人称、"
                                + "口语化、像随手发的那样，不超过80个字，不要带任何标签、不要@任何人、不要话题号。）")
                        .textOrEmpty());
            } catch (Exception e) {
                log.warn("朋友圈内容生成失败: {}", e.getMessage());
            }
            if (content == null || content.isBlank()) {
                client.sendText(msg.fromWxid(), "……一时想不好发什么，等会儿再说啦");
                return true;
            }
        }
        boolean ok = momentPoster.post(content, "主人指令");
        client.sendText(msg.fromWxid(), ok ? "发好啦，快去朋友圈看✨" : "呜……朋友圈没发出去，失败了");
        return true;
    }

    private String toPlainText(com.zh.agent.component.ReplyResult reply) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        return tagParser.parse(reply.text()).displayText().trim();
    }

    private WeChatMsgParser newParser() {
        String[] kws = bot.getGroupTriggerKeywords() == null || bot.getGroupTriggerKeywords().isEmpty()
                ? DEFAULT_KEYWORDS
                : bot.getGroupTriggerKeywords().toArray(new String[0]);
        return new WeChatMsgParser(bot.getWechatSelfWxid(), kws);
    }

    private void learnSelfWxid(WeChatMsg msg) {
        if (msg.isGroup() || msg.toWxid() == null || msg.toWxid().isBlank()) {
            return;
        }
        String configured = bot.getWechatSelfWxid();
        if (!msg.toWxid().equals(configured)) {
            log.warn("wechatSelfWxid 配置（{}）与实际收件 wxid（{}）不符，已自动修正（点保存持久化）",
                    configured, msg.toWxid());
            bot.setWechatSelfWxid(msg.toWxid());
        }
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() <= 60 ? s : s.substring(0, 60) + "...");
    }

    private boolean track(long msgId) {
        if (seenMsgIds.add(msgId)) {
            seenOrder.add(msgId);
            while (seenOrder.size() > MAX_TRACKED) {
                Long old = seenOrder.poll();
                if (old != null) {
                    seenMsgIds.remove(old);
                }
            }
            return true;
        }
        return false;
    }
}
