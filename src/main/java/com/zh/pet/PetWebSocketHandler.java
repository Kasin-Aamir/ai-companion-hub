package com.zh.pet;

import com.zh.config.QQBotProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * 桌宠通道的入站处理。
 *
 * <p>开关关闭时拒绝连接，避免未启用的功能占用资源；
 * 各命令分发到对应服务，保持处理器本身只做路由。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PetWebSocketHandler extends TextWebSocketHandler {

    private final QQBotProperties bot;
    private final PetPushService pushService;
    private final PetCallService callService;
    private final PetTouchService touchService;
    private final PetScreenService screenService;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        if (!bot.isPetEnabled()) {
            log.info("桌宠连接被拒绝（petEnabled=false）：{}", session.getId());
            close(session);
            return;
        }
        pushService.register(session);
        pushService.pushScreenWatch();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        pushService.unregister(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        PetEventCodec.PetCommand cmd = PetEventCodec.decode(message.getPayload());
        if (cmd == null) return;
        try {
            switch (cmd.type()) {

                case POKE, TOUCH -> touchService.touch(bot.getMasterQq(), cmd.text());
                case PING -> {
                    synchronized (session) {
                        session.sendMessage(new TextMessage(PetEventCodec.pong()));
                    }
                }

                case GET_STATE -> pushService.pushStateByUserId(bot.getMasterQq());

                case CALL_START -> callService.startCall(bot.getMasterQq());
                case CALL_TEXT -> callService.handleCallText(bot.getMasterQq(), cmd.text());
                case CALL_END -> callService.endCall(bot.getMasterQq());

                case SCREEN -> screenService.handleScreen(bot.getMasterQq(), cmd.image(), cmd.force());

                case GET_MEMORIES -> pushService.pushMemories(bot.getMasterQq());
            }
        } catch (Exception e) {
            log.warn("处理桌宠命令失败：{}", e.getMessage());
        }
    }

    private void close(WebSocketSession session) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION);
        } catch (Exception e) {
            log.debug("拒绝连接时关闭会话失败（对端已断开属正常）: {}", e.getMessage());
        }
    }
}
