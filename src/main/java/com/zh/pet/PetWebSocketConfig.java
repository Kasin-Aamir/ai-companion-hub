package com.zh.pet;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * 桌宠 WebSocket 端点注册（PLAN §11）。
 * <p>
 * 复用主服务 8080 端口（spring-boot-starter-websocket 已在 pom，零新增依赖）；
 * 桌宠与 bot 同机部署走 127.0.0.1，跨机时由防火墙/反代控制，不做静态条件装配——
 * 开关在 {@link PetWebSocketHandler} 握手时按 petEnabled 动态判定。
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class PetWebSocketConfig implements WebSocketConfigurer {

    private final PetWebSocketHandler petWebSocketHandler;

    /**
     * WS 大帧缓冲：屏幕截图走 base64 文本帧（约 200~400KB），
     * 容器默认 8KB 会直接 1009 断连，必须放大。
     */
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
        // CorsRegistry 不覆盖 WS 握手，allowed origins 必须在此设置
        registry.addHandler(petWebSocketHandler, "/ws/pet")
                .setAllowedOrigins("*");
    }
}
