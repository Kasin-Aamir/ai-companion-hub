package com.zh.pet;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 桌宠通道的 WebSocket 注册。
 *
 * <p>放宽消息缓冲上限，是因为截图以 Base64 传输，默认缓冲不足以容纳。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class PetWebSocketConfig implements WebSocketConfigurer {

    private final PetWebSocketHandler petWebSocketHandler;

    @org.springframework.context.annotation.Bean
    public org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean webSocketContainer() {
        org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean container =
                new org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean();
        container.setMaxTextMessageBufferSize(2 * 1024 * 1024);
        container.setMaxBinaryMessageBufferSize(2 * 1024 * 1024);
        return container;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {

        registry.addHandler(petWebSocketHandler, "/ws/pet")
                .setAllowedOrigins("*");
    }
}
