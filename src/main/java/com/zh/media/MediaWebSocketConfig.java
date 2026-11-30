package com.zh.media;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 媒体 agent WebSocket 端点注册（media-agent，抖音/B站接入 P0）。
 * <p>
 * 复用主服务 8080 端口；WS 大帧缓冲（分镜图 base64 走文本帧）已由
 * PetWebSocketConfig 的 ServletServerContainerFactoryBean 全局生效（2MB），此处不再重复定义。
 * 开关（mediaEnabled）与鉴权（mediaAgentToken）在 {@link MediaWebSocketHandler} 握手后动态判定。
 */
@Configuration
@RequiredArgsConstructor
public class MediaWebSocketConfig implements WebSocketConfigurer {

    private final MediaWebSocketHandler mediaWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        // CorsRegistry 不覆盖 WS 握手，allowed origins 必须在此设置（与 /ws/pet 同）
        registry.addHandler(mediaWebSocketHandler, "/ws/media")
                .setAllowedOrigins("*");
    }
}
