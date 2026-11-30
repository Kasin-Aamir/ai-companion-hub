package com.zh.wechat;

import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * WeChatPadPro WebSocket 收消息客户端（PLAN §13，2026-11-03 替换 HTTP 轮询）。
 * <p>
 * 为什么弃用 {@code message/HttpSyncMsg} 轮询：实测每次轮询都泄漏服务端 redis 连接
 * （约 1 个/秒），`maxclients` 多大都会被打满，登录初始化因此永远失败（state 卡在已扫码）。
 * 协议方标准收消息方式是 WS 常驻连接（{@code /ws/GetSyncMsg?key=<token>}，握手已实测 101）。
 * <p>
 * 断线自动重连（指数退避）；token 变更时自动重连到新设备会话。
 * 降级死命令：WS 断开/消息解析失败只记日志，绝不影响 QQ 主流程。
 */
@Slf4j
@Component
public class WeChatWsClient {

    private final QQBotProperties bot;
    private final WeChatService service;
    private final AtomicBoolean reconnecting = new AtomicBoolean(false);

    private volatile WebSocketClient client;
    /** 当前连接使用的 token（变更时重建连接） */
    private volatile String boundToken = "";

    public WeChatWsClient(QQBotProperties bot, WeChatService service) {
        this.bot = bot;
        this.service = service;
    }

    /** 启动引导：enabled 且有 token 时建连；之后由 monitor() 保活 */
    public void connectIfReady() {
        if (!bot.isWechatEnabled()) {
            return;
        }
        String token = bot.getWechatToken();
        if (token.isBlank()) {
            return;
        }
        WebSocketClient c = client;
        if (c != null && token.equals(boundToken) && c.isOpen()) {
            return;
        }
        startClient(token);
    }

    private synchronized void startClient(String token) {
        WebSocketClient c = client;
        if (c != null && token.equals(boundToken) && c.isOpen()) {
            return; // 双重检查
        }
        try {
            URI uri = URI.create(wsUrl(token));
            WebSocketClient fresh = new WebSocketClient(uri) {
                @Override
                public void onOpen(ServerHandshake handshake) {
                    boundToken = token;
                    reconnecting.set(false);
                    log.info("💬 微信 WS 已连接，开始接收消息（{}）", uri);
                }

                @Override
                public void onMessage(String message) {
                    try {
                        service.onWsMessage(message);
                    } catch (Exception e) {
                        log.warn("💬 WS 消息处理异常（忽略）: {}", e.getMessage());
                    }
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    log.warn("💬 微信 WS 断开: code={} reason={} remote={}", code, reason, remote);
                    scheduleReconnect(token);
                }

                @Override
                public void onError(Exception ex) {
                    log.warn("💬 微信 WS 错误: {}", ex == null ? "" : ex.getMessage());
                }
            };
            client = fresh;
            fresh.connectBlocking(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("💬 微信 WS 建连失败（稍后重试）: {}", e.getMessage());
            scheduleReconnect(token);
        }
    }

    /** 保活监视：token 变了重连；断了重连（指数退避 10s→上限 2min） */
    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 10_000)
    public void monitor() {
        if (!bot.isWechatEnabled()) {
            return;
        }
        String token = bot.getWechatToken();
        if (token.isBlank()) {
            return;
        }
        WebSocketClient c = client;
        boolean alive = c != null && c.isOpen() && token.equals(boundToken);
        if (!alive) {
            connectIfReady();
        }
    }

    private void scheduleReconnect(String token) {
        if (!reconnecting.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            long delay = 10_000;
            try {
                while (!token.equals(boundToken) || client == null || !client.isOpen()) {
                    Thread.sleep(delay);
                    delay = Math.min(delay * 2, 120_000);
                    connectIfReady();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                reconnecting.set(false);
            }
        }, "wechat-ws-reconnector");
        t.setDaemon(true);
        t.start();
    }

    /** http(s)://host:port → ws(s)://host:port + /ws/GetSyncMsg?key=<token> */
    private String wsUrl(String token) {
        String base = bot.getWechatApiUrl();
        String ws = base.startsWith("https://") ? "wss://" + base.substring(8)
                : base.startsWith("http://") ? "ws://" + base.substring(7)
                : base;
        if (ws.endsWith("/")) {
            ws = ws.substring(0, ws.length() - 1);
        }
        return ws + "/ws/GetSyncMsg?key=" + token;
    }
}
