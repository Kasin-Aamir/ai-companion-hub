package com.zh.media;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 媒体通道的 WebSocket 注册。
 */
@Configuration
@RequiredArgsConstructor
public class MediaWebSocketConfig implements WebSocketConfigurer {

    private final MediaWebSocketHandler mediaWebSocketHandler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {

        registry.addHandler(mediaWebSocketHandler, "/ws/media")
                .setAllowedOrigins("*");
    }
}
