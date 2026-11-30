package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 媒体 agent 推送服务：所有 bot → agent 的指令唯一出口（P1 私信动作）。
 * <p>
 * 结构与 {@link com.zh.pet.PetPushService} 同款：会话注册表 + synchronized 发送 +
 * 异常即摘除。降级死命令：任何异常只记 warn 后丢弃，绝不影响聊天主流程；
 * mediaEnabled=false 时整体短路。
 */
@Slf4j
@Service
public class MediaPushService {

    private final QQBotProperties bot;
    private final List<WebSocketSession> sessions = new CopyOnWriteArrayList<>();

    public MediaPushService(QQBotProperties bot) {
        this.bot = bot;
    }

    // ===== 会话管理（MediaWebSocketHandler 回调）=====

    public void register(WebSocketSession session) {
        sessions.add(session);
    }

    public void unregister(WebSocketSession session) {
        sessions.remove(session);
    }

    // ===== 指令出口 =====

    /** 发抖音私信文本 */
    public void sendDm(String toId, String toName, String text) {
        broadcast(MediaEventCodec.dmSend(toId, toName, text));
    }

    /** 分享当前/最近观看的视频卡片 */
    public void sendShareVideo(String toId, String toName, String videoId) {
        broadcast(MediaEventCodec.dmShareVideo(toId, toName, videoId));
    }

    /** P3 点单评论阶段1：让 agent 看一条新视频并上报候选（评论文本由 bot AI 生成） */
    public void sendCommentRequest(String toId, String toName) {
        broadcast(MediaEventCodec.commentRequest(toId, toName));
    }

    /** P3 点单评论阶段2：把 AI 生成的评论文本交给 agent 发布 */
    public void sendCommentSend(String toId, String toName, String text) {
        broadcast(MediaEventCodec.commentSend(toId, toName, text));
    }

    /**
     * 下发额度体系（P2）：bot-config.json → agent。两个触发点——
     * agent 接入时（重连/重启都能拿到最新值）和后台保存配置时（热更生效）。
     */
    public void sendLimits() {
        broadcast(MediaEventCodec.limits(
                bot.getMediaFeedStartHour(), bot.getMediaFeedEndHour(),
                bot.getMediaWatchDailyMinutes(), bot.getMediaWatchDailyCount(),
                bot.getMediaShareDailyLimit(),
                bot.getMediaCommentDailyLimit(), bot.getMediaShareIntervalMinutes(),
                bot.getMediaReadDelayMinSec(), bot.getMediaReadDelayMaxSec(),
                bot.getMediaSkipKeywords(), bot.getMediaWatchMinDurationSec()));
    }

    // ===== 广播 =====

    private void broadcast(String json) {
        if (!bot.isMediaEnabled()) return;
        if (sessions.isEmpty()) {
            log.warn("📺 没有在线的 media agent，指令丢弃");
            return;
        }
        TextMessage msg = new TextMessage(json);
        for (WebSocketSession s : sessions) {
            try {
                if (s.isOpen()) {
                    synchronized (s) {
                        s.sendMessage(msg);
                    }
                }
            } catch (Exception e) {
                log.warn("📺 媒体指令推送失败，丢弃该客户端：{}", e.getMessage());
                sessions.remove(s);
            }
        }
    }
}
