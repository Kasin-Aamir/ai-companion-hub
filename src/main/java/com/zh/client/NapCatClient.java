package com.zh.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import com.zh.handler.MessageHandler;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.java_websocket.handshake.ServerHandshake;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * QQ 协议端的连接管理。
 *
 * <p>断线重连与心跳探活放在同一处，是为了让「连接是否可用」只有一个判定来源；
 * 事件长时间不来或探活失败即判定失联，避免消息静默丢失。
 */
@Slf4j
@Component
public class NapCatClient {

    private final QQBotProperties bot;
    private final MessageHandler messageHandler;
    private final QQMessageSender messageSender;
    private final AtomicBoolean reconnecting = new AtomicBoolean(false);
    private volatile WebSocketClient client;

    private volatile long lastEventAt = System.currentTimeMillis();

    private volatile long lastProbeOkAt = 0L;

    private static final String PROBE_ECHO = "__probe_status__";

    private static final long PROBE_INTERVAL_MS = 60_000L;

    private static final long STALE_EVENT_MS = 180_000L;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public NapCatClient(QQBotProperties bot, MessageHandler messageHandler, QQMessageSender messageSender) {
        this.bot = bot;
        this.messageHandler = messageHandler;
        this.messageSender = messageSender;
    }

    public boolean wsOpen() {
        WebSocketClient ws = this.client;
        return ws != null && ws.isOpen();
    }

    @PostConstruct
    public void start() {
        WebSocketClient ws = buildClient();
        client = ws;
        ws.connect();
    }

    private WebSocketClient buildClient() {
        try {
            return new WebSocketClient(new URI(bot.getNapcatUrl())) {
                @Override
                public void onOpen(ServerHandshake handshakedata) {
                    reconnecting.set(false);
                    lastEventAt = System.currentTimeMillis();
                    lastProbeOkAt = System.currentTimeMillis();
                    messageSender.register(this);
                    log.info("成功连上 NapCat！发送出口已刷新");
                }

                @Override
                public void onMessage(String message) {
                    lastEventAt = System.currentTimeMillis();

                    if (messageSender.tryHandleEcho(message)) {
                        return;
                    }

                    if (message.contains(PROBE_ECHO)) {
                        handleProbeResponse(message);
                        return;
                    }
                    messageHandler.handle(message);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    log.warn("连接断开: code={} reason={} remote={}", code, reason, remote);
                    scheduleReconnect();
                }

                @Override
                public void onError(Exception ex) {
                    log.error("WebSocket 错误", ex);
                }
            };
        } catch (Exception e) {
            throw new IllegalStateException("NapCat WebSocket 地址非法: " + bot.getNapcatUrl(), e);
        }
    }

    private void scheduleReconnect() {
        // CAS 抢占重连权：探活、发送失败、启动三条路径都可能触发，只允许一个线程去连，
        // 否则会同时建出多个 WebSocket，互相把对方挤掉。
        if (!reconnecting.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            // 起始 20 秒、失败翻倍、5 分钟封顶：NapCat 重启常要几十秒，固定间隔只会空转刷日志。
            long delay = 20_000;
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    log.info("{} 秒后尝试重连 NapCat...", delay / 1000);
                    Thread.sleep(delay);
                    WebSocketClient old = client;
                    if (old != null) {
                        old.closeBlocking();
                    }
                    WebSocketClient fresh = buildClient();
                    client = fresh;
                    fresh.connect();

                    long start = System.currentTimeMillis();
                    while (reconnecting.get()
                            && System.currentTimeMillis() - start < delay + 15_000) {
                        Thread.sleep(500);
                        if (!reconnecting.get()) {
                            log.info("NapCat 重连成功");
                            return;
                        }
                    }
                    delay = Math.min(delay * 2, 300_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception e) {
                    log.warn("重连失败: {}", e.getMessage());
                    delay = Math.min(delay * 2, 300_000);
                }
            }
        }, "napcat-reconnector");
        t.setDaemon(true);
        t.start();
    }

    @Scheduled(fixedDelay = PROBE_INTERVAL_MS, initialDelay = 15_000)
    public void probe() {
        WebSocketClient c = client;
        if (c == null || !c.isOpen()) {

            return;
        }
        long now = System.currentTimeMillis();

        long idle = now - lastEventAt;
        // 只看 isOpen 不够：连接可能已经半死（TCP 还在、对端不回），用「多久没收到事件」判活。
        if (idle > STALE_EVENT_MS) {
            log.warn("探活发现通道静默 {} 秒（超过阈值 {} 秒），判定为半死连接，强制重连",
                    idle / 1000, STALE_EVENT_MS / 1000);
            forceReconnect();
            return;
        }

        try {
            c.send("{\"action\":\"get_status\",\"params\":{},\"echo\":\"" + PROBE_ECHO + "\"}");
            log.debug("主动探活已发送");
        } catch (Exception e) {
            log.warn("探活发送失败，触发重连: {}", e.getMessage());
            forceReconnect();
        }
    }

    private void handleProbeResponse(String message) {
        if (probeSaysOnline(message)) {
            lastProbeOkAt = System.currentTimeMillis();
            if (messageSender.setAccountOnline(true)) {
                log.info("探活确认账号已恢复在线，恢复主动发送");
            }
            return;
        }
        log.warn("探活判定账号已离线/被风控: {}", message);
        if (messageSender.setAccountOnline(false)) {
            log.warn("已暂停一切主动发送，等待 NapCat 重新登录后探活自动恢复");
        }
    }

    static boolean probeSaysOnline(String message) {
        try {
            JsonNode root = MAPPER.readTree(message);
            if (root.path("retcode").asInt(0) != 0) {
                return false;
            }
            JsonNode data = root.path("data");
            if (data.isObject() && data.hasNonNull("online")) {
                return data.get("online").asBoolean();
            }
            return true;
        } catch (Exception e) {
            return true;
        }
    }

    private void forceReconnect() {
        if (reconnecting.get()) {

            return;
        }
        reconnecting.set(false);
        scheduleReconnect();
    }

    @Scheduled(fixedDelay = 300_000, initialDelay = 300_000)
    public void healthCheck() {
        WebSocketClient c = client;
        if (c != null && !c.isOpen() && !reconnecting.get()) {
            log.warn("心跳发现连接已断开，触发重连");
            reconnecting.set(false);
            scheduleReconnect();
        }
    }
}
