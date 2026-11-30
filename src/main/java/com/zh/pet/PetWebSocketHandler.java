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
 * 桌宠 WebSocket 处理器（端点 /ws/pet，PLAN §11）。
 * <p>
 * 入站只有 poke（= 主人戳幽幽，复用 NapCat 戳一戳反应链路）与 ping（心跳）；
 * 出站事件全部经 {@link PetPushService}。petEnabled=false 时拒绝新连接。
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
            log.info("🐾 桌宠连接被拒绝（petEnabled=false）：{}", session.getId());
            close(session);
            return;
        }
        pushService.register(session);
        pushService.pushScreenWatch(); // 屏幕偷看配置随连接下发（自动偷看的开关/间隔）
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        pushService.unregister(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        PetEventCodec.PetCommand cmd = PetEventCodec.decode(message.getPayload());
        if (cmd == null) return; // 非法载荷静默丢弃
        try {
            switch (cmd.type()) {
                // 桌宠点击/分区触摸（连击版）：只与桌宠互动（气泡+语音），不发 QQ 消息；
                // QQ 原生戳一戳仍走 MessageHandler.reactToPoke 的旧链路
                case POKE, TOUCH -> touchService.touch(bot.getMasterQq(), cmd.text());
                case PING -> {
                    synchronized (session) {
                        session.sendMessage(new TextMessage(PetEventCodec.pong()));
                    }
                }
                // 桌宠右键"查看状态"：按需拉取主人最新数值
                case GET_STATE -> pushService.pushStateByUserId(bot.getMasterQq());
                // 打电话（PLAN §11.6）：重活（LLM+TTS）在 PetCallService 单线程里做，这里只投递
                case CALL_START -> callService.startCall(bot.getMasterQq());
                case CALL_TEXT -> callService.handleCallText(bot.getMasterQq(), cmd.text());
                case CALL_END -> callService.endCall(bot.getMasterQq());
                // 屏幕偷看（PLAN §11.8）：base64 截屏 → 视觉吐槽 → 气泡；限流在 PetScreenService
                case SCREEN -> screenService.handleScreen(bot.getMasterQq(), cmd.image(), cmd.force());
                // 记忆可视化（PLAN §11.9）：桌宠"查看状态"面板按需拉取
                case GET_MEMORIES -> pushService.pushMemories(bot.getMasterQq());
            }
        } catch (Exception e) {
            log.warn("🐾 处理桌宠命令失败：{}", e.getMessage());
        }
    }

    private void close(WebSocketSession session) {
        try {
            session.close(CloseStatus.POLICY_VIOLATION);
        } catch (Exception e) {
            log.debug("🐾 拒绝连接时关闭会话失败（对端已断开属正常）: {}", e.getMessage());
        }
    }
}
