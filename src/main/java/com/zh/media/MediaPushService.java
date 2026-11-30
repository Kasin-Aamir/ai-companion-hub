package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 媒体通道的推送。
 *
 * <p>用写时复制列表维护会话，是为了在推送遍历时允许连接并发增删，
 * 避免遍历期间抛并发修改异常。
 */
@Slf4j
@Service
public class MediaPushService {

    private final QQBotProperties bot;
    private final List<WebSocketSession> sessions = new CopyOnWriteArrayList<>();

    public MediaPushService(QQBotProperties bot) {
        this.bot = bot;
    }

    public void register(WebSocketSession session) {
        sessions.add(session);
    }

    public void unregister(WebSocketSession session) {
        sessions.remove(session);
    }

    public void sendDm(String toId, String toName, String text) {
        broadcast(MediaEventCodec.dmSend(toId, toName, text));
    }

    public void sendShareVideo(String toId, String toName, String videoId) {
        broadcast(MediaEventCodec.dmShareVideo(toId, toName, videoId));
    }

    public void sendCommentRequest(String toId, String toName) {
        broadcast(MediaEventCodec.commentRequest(toId, toName));
    }

    public void sendCommentSend(String toId, String toName, String text) {
        broadcast(MediaEventCodec.commentSend(toId, toName, text));
    }

    public void sendLimits() {
        broadcast(MediaEventCodec.limits(
                bot.getMediaFeedStartHour(), bot.getMediaFeedEndHour(),
                bot.getMediaWatchDailyMinutes(), bot.getMediaWatchDailyCount(),
                bot.getMediaShareDailyLimit(),
                bot.getMediaCommentDailyLimit(), bot.getMediaShareIntervalMinutes(),
                bot.getMediaReadDelayMinSec(), bot.getMediaReadDelayMaxSec(),
                bot.getMediaSkipKeywords(), bot.getMediaWatchMinDurationSec()));
    }

    private void broadcast(String json) {
        if (!bot.isMediaEnabled()) return;
        if (sessions.isEmpty()) {
            log.warn("没有在线的 media agent，指令丢弃");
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
                log.warn("媒体指令推送失败，丢弃该客户端：{}", e.getMessage());
                sessions.remove(s);
            }
        }
    }
}
