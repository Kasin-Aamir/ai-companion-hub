package com.zh.media;

import com.zh.config.QQBotProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;

/**
 * 媒体通道的入站处理。
 *
 * <p>开关关闭时直接拒绝连接，是为了让未启用的渠道不占用连接资源，
 * 也避免误以为功能已生效。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MediaWebSocketHandler extends TextWebSocketHandler {

    private final QQBotProperties bot;
    private final MediaWatchService watchService;
    private final MediaDmService dmService;
    private final MediaPushService pushService;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        if (!bot.isMediaEnabled()) {
            log.info("媒体 agent 连接被拒绝（mediaEnabled=false）：{}", session.getId());
            close(session);
            return;
        }
        if (!tokenOk(session)) {
            log.warn("媒体 agent 连接被拒绝（token 不匹配）：{}", session.getId());
            close(session);
            return;
        }
        pushService.register(session);

        pushService.sendLimits();
        log.info("媒体 agent 已连接：{}（{}）", session.getId(), session.getUri());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        pushService.unregister(session);
        log.info("媒体 agent 断开：{}（{}）", session.getId(), status);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        MediaEventCodec.MediaEvent event = MediaEventCodec.decode(message.getPayload());
        if (event == null) return;
        try {
            switch (event.type()) {
                case PING -> {
                    synchronized (session) {
                        session.sendMessage(new TextMessage(MediaEventCodec.pong()));
                    }
                }

                case WATCH_SUMMARY ->
                        watchService.handleWatchSummary(event.platform(), event.videos(), event.note());
                case STATUS -> log.info("媒体 agent 状态（{}）：{}", event.platform(), event.text());

                case DM_MESSAGE ->
                        dmService.handleDm(event.platform(), event.senderId(), event.senderName(),
                                event.text(), event.msgId());

                case SHARE_DONE ->
                        watchService.handleShareDone(event.platform(), event.videos(), event.note());

                case COMMENT_EVENT ->
                        watchService.handleCommentEvent(event.platform(), event.videos(),
                                event.note(), event.text());
            }
        } catch (Exception e) {
            log.warn("处理媒体 agent 事件失败：{}", e.getMessage());
        }
    }

    private boolean tokenOk(WebSocketSession session) {
        String expected = bot.getMediaAgentToken();
        if (expected == null || expected.isBlank()) return true;
        URI uri = session.getUri();
        if (uri == null) return false;
        String given = UriComponentsBuilder.fromUri(uri).build()
                .getQueryParams().getFirst("token");
        return expected.equals(given);
    }

    private void close(WebSocketSession session) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION);
        } catch (Exception e) {
            log.debug("拒绝连接时关闭会话失败（对端已断开属正常）: {}", e.getMessage());
        }
    }
}
