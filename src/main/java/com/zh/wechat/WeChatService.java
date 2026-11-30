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
 * 微信消息编排（PLAN §13，2026-11-03 迁移到 WeChatPadPro）：HTTP 轮询 → 解析 → 群/私聊路由
 * → 复用现有 AI 链路 → 文本回复。
 * <p>
 * 复用面（只接不造）：
 * <ul>
 *   <li>{@link AIService#getAIReply} —— 人设/历史/好感度/记忆全量复用，wxid 经 {@link WeChatIds}
 *       映射成稳定 long，微信身份是独立画像（与 QQ 好感度互不干扰）；</li>
 *   <li>{@link ProactiveGate#markUserActive} —— 疲劳度/活跃锁同源；</li>
 *   <li>{@link ReplyTagParser#parse} + {@code displayText()} —— 微信 v1 只发纯文本，
 *       标签全部剥掉、竖线换行。</li>
 * </ul>
 * 微信侧指令：私聊主人「发朋友圈 xxx」（xxx 空则由 AI 现写），交给 MomentPoster 执行。
 * <p>
 * 降级死命令：wechatEnabled=false / 解析失败 / AI 空回复 / 发送失败 → 记日志静默跳过，
 * 绝不影响 QQ 聊天主流程。轮询异常连续出现时自动退避（拉长间隔），恢复后自愈。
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

    /** 微信消息处理线程池：与 QQ 的 4 线程独立，互不占坑（2026-11-05 补命名/daemon/停机钩子） */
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

    /** 停机时中断在跑的微信消息任务（线程已设 daemon，双保险） */
    @jakarta.annotation.PreDestroy
    public void shutdown() {
        executor.shutdownNow();
    }

    /**
     * WS 收消息入口（PLAN §13）：WeChatWsClient 收到一帧原文就投到这里。
     * 帧可能是单条消息 JSON，也可能是 {"Data":[...]} 批量形态——解析器已做防御式兼容。
     * <p>
     * 2026-11-03 弃用 HttpSyncMsg 轮询：实测每次轮询泄漏服务端 redis 连接（约 1 个/秒），
     * 连接池被打满后登录初始化永远失败（state 卡在已扫码）。WS 是协议方标准收消息方式。
     */
    public void onWsMessage(String raw) {
        try {
            List<WeChatMsg> msgs = newParser().parse(raw);
            if (msgs.isEmpty()) {
                return; // 登录状态推送/心跳/非文本，静默
            }
            for (WeChatMsg msg : msgs) {
                learnSelfWxid(msg);
                if (msg.isGroup()) {
                    log.info("💬 收到微信群聊 room={} sender={} 内容={}", msg.fromWxid(), msg.senderWxid(),
                            abbreviate(msg.content()));
                } else {
                    log.info("💬 收到微信私聊 from={} (to={}) 内容={}", msg.fromWxid(), msg.toWxid(),
                            abbreviate(msg.content()));
                }
                dispatch(msg);
            }
        } catch (Exception e) {
            log.warn("💬 WS 消息解析异常（静默降级）: {}", e.getMessage());
        }
    }

    /** 单条消息分发：去重 → 指令 → AI → 回复 */
    private void dispatch(WeChatMsg msg) {
        executor.submit(() -> {
            try {
                // 去重（同步消息偶发重推）
                if (msg.msgId() != 0 && !track(msg.msgId())) {
                    return;
                }

                // 微信侧主人指令：发朋友圈（命中即消费，不走 AI 聊天）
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

                // 疲劳度/活跃锁与 QQ 同源记账（内部吞异常）
                proactiveGate.markUserActive(userId);

                com.zh.agent.component.ReplyResult reply =
                        aiService.getAIReply(userId, msg.content(), msg.isGroup(), groupId, "CHAT");
                String text = toPlainText(reply);
                if (text.isBlank()) {
                    log.info("💬 微信 AI 回复为空，跳过发送（from={}）", msg.fromWxid());
                    return;
                }
                client.sendText(msg.fromWxid(), text);
            } catch (Exception e) {
                log.warn("💬 微信消息处理异常（静默降级）: {}", e.getMessage());
            }
        });
    }

    /**
     * 微信私聊主人指令「发朋友圈 xxx」。命中返回 true。
     * 显式指令不过闸（同 QQ 发说说约定），受 wechatEnabled 总开关约束。
     */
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
            // 没指定内容：让她自己现写一条（persona 用 QQ 主人上下文，人设同一套）
            try {
                content = com.zh.qzone.QzoneTexts.normalize(aiService.generateProactiveMessage(
                        bot.getMasterQq(),
                        "（系统提示：主人让你自己发一条微信朋友圈。直接输出朋友圈正文：第一人称、"
                                + "口语化、像随手发的那样，不超过80个字，不要带任何标签、不要@任何人、不要话题号。）")
                        .textOrEmpty());
            } catch (Exception e) {
                log.warn("💬 朋友圈内容生成失败: {}", e.getMessage());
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

    /** AI 回复 → 微信纯文本：剥全部标签（voice/selfie/zone/moment/情绪），分段以换行拼接 */
    private String toPlainText(com.zh.agent.component.ReplyResult reply) {
        if (reply == null || reply.isBlank()) {
            return "";
        }
        return tagParser.parse(reply.text()).displayText().trim();
    }

    /** 解析器：selfWxid / 群唤醒词来自可热更配置（群唤醒词复用 QQ 的 groupTriggerKeywords） */
    private WeChatMsgParser newParser() {
        String[] kws = bot.getGroupTriggerKeywords() == null || bot.getGroupTriggerKeywords().isEmpty()
                ? DEFAULT_KEYWORDS
                : bot.getGroupTriggerKeywords().toArray(new String[0]);
        return new WeChatMsgParser(bot.getWechatSelfWxid(), kws);
    }

    /**
     * 自动学习 bot 真实 wxid（2026-11-03）：用户常把"微信号别名"（如 example_wxid）填进
     * wechatSelfWxid，而协议消息里是内部 wxid（wxid_xxx）——硬匹配会把消息全丢。
     * 私聊消息的收件人就是 bot 真实 wxid，配置不符时自动修正（仅内存，点保存持久化）。
     */
    private void learnSelfWxid(WeChatMsg msg) {
        if (msg.isGroup() || msg.toWxid() == null || msg.toWxid().isBlank()) {
            return;
        }
        String configured = bot.getWechatSelfWxid();
        if (!msg.toWxid().equals(configured)) {
            log.warn("💬 wechatSelfWxid 配置（{}）与实际收件 wxid（{}）不符，已自动修正（点保存持久化）",
                    configured, msg.toWxid());
            bot.setWechatSelfWxid(msg.toWxid());
        }
    }

    private static String abbreviate(String s) {
        return s == null ? "" : (s.length() <= 60 ? s : s.substring(0, 60) + "...");
    }

    /** 消息去重：先进先出清理，容量内不重复处理 */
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
