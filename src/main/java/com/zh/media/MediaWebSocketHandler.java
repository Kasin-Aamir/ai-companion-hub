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
 * 媒体 agent WebSocket 处理器（端点 /ws/media）。
 * <p>
 * media-agent 是"眼睛和手"（Playwright 驱动浏览器刷抖音），大脑仍在 bot：
 * 入站目前只有 ping（心跳）/ watch_summary（观后摘要）/ status（状态播报）；
 * 出站事件后续经 MediaPushService 扩展。mediaEnabled=false 拒绝新连接。
 * <p>
 * 鉴权：与桌宠（/ws/pet）不同，media-agent 未来要跨机连服务器，所以握手时校验
 * bot-config.json 的 mediaAgentToken（URL 参数 ?token=...）；留空表示不校验（同机调试）。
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
            log.info("📺 媒体 agent 连接被拒绝（mediaEnabled=false）：{}", session.getId());
            close(session);
            return;
        }
        if (!tokenOk(session)) {
            log.warn("📺 媒体 agent 连接被拒绝（token 不匹配）：{}", session.getId());
            close(session);
            return;
        }
        pushService.register(session);
        // 接入即下发额度体系（P2）：agent 重启/重连都从这里拿到最新限额
        pushService.sendLimits();
        log.info("📺 媒体 agent 已连接：{}（{}）", session.getId(), session.getUri());
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        pushService.unregister(session);
        log.info("📺 媒体 agent 断开：{}（{}）", session.getId(), status);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        MediaEventCodec.MediaEvent event = MediaEventCodec.decode(message.getPayload());
        if (event == null) return; // 非法载荷静默丢弃
        try {
            switch (event.type()) {
                case PING -> {
                    synchronized (session) {
                        session.sendMessage(new TextMessage(MediaEventCodec.pong()));
                    }
                }
                // 摘要转述是重活（LLM），MediaWatchService 内部单线程池串行化，这里只投递
                case WATCH_SUMMARY ->
                        watchService.handleWatchSummary(event.platform(), event.videos(), event.note());
                case STATUS -> log.info("📺 媒体 agent 状态（{}）：{}", event.platform(), event.text());
                // 抖音私信（P1）：重活（LLM）在 MediaDmService 单线程池串行化，这里只投递
                case DM_MESSAGE ->
                        dmService.handleDm(event.platform(), event.senderId(), event.senderName(),
                                event.text(), event.msgId());
                // 点单分享回执（P1-6）：LLM 评语重活，同样由 MediaWatchService 单线程池串行化
                case SHARE_DONE ->
                        watchService.handleShareDone(event.platform(), event.videos(), event.note());
                // 点单评论事件（P3）：candidate→AI 生成评语下发；done→写记忆/历史
                case COMMENT_EVENT ->
                        watchService.handleCommentEvent(event.platform(), event.videos(),
                                event.note(), event.text());
            }
        } catch (Exception e) {
            log.warn("📺 处理媒体 agent 事件失败：{}", e.getMessage());
        }
    }

    private boolean tokenOk(WebSocketSession session) {
        String expected = bot.getMediaAgentToken();
        if (expected == null || expected.isBlank()) return true; // 未配置=不校验（同机调试）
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
            log.debug("📺 拒绝连接时关闭会话失败（对端已断开属正常）: {}", e.getMessage());
        }
    }
}
