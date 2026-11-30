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
 * NapCat WebSocket 连接管理。
 * 职责单一：只负责建连、收消息分发、断线自动重连。
 *
 * 关键修复：不再用 @Bean 暴露 WebSocketClient。
 * 因为断线重连后会创建新的 WebSocketClient 实例，
 * 其他组件通过 @Bean 注入的永远是旧实例（已关闭的连接），
 * 导致主动消息/摸鱼报警在第一次断线后永远发不出去。
 *
 * 现在每次建连成功（含重连）都会调用 qqMessageSender.register()，
 * 统一发送出口始终指向"当前"连接。
 */
@Slf4j
@Component
public class NapCatClient {

    private final QQBotProperties bot;
    private final MessageHandler messageHandler;
    private final QQMessageSender messageSender;
    private final AtomicBoolean reconnecting = new AtomicBoolean(false);
    private volatile WebSocketClient client;

    /** 最近一次收到任意事件的时间戳（含心跳），用于判断"连着但没数据"的半死连接 */
    private volatile long lastEventAt = System.currentTimeMillis();
    /** 最近一次主动探活收到成功响应的时间戳 */
    private volatile long lastProbeOkAt = 0L;
    /** 探活用的 echo 标记，用于把探活响应和业务响应区分开 */
    private static final String PROBE_ECHO = "__probe_status__";
    /** 探活间隔：60 秒。比 5 分钟兜底心跳更灵敏，能更快发现假在线 */
    private static final long PROBE_INTERVAL_MS = 60_000L;
    /** 超过该时长没收到任何事件，就认为连接已半死，强制重连 */
    private static final long STALE_EVENT_MS = 180_000L;
    /** 探活响应解析用（probeSaysOnline 是静态纯函数，mapper 也得静态） */
    private static final ObjectMapper MAPPER = new ObjectMapper();

    public NapCatClient(QQBotProperties bot, MessageHandler messageHandler, QQMessageSender messageSender) {
        this.bot = bot;
        this.messageHandler = messageHandler;
        this.messageSender = messageSender;
    }

    /** WS 连接是否在位（后台体检用）；client 尚未创建或未 open 都算断 */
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
                    log.info("✅ 成功连上 NapCat！发送出口已刷新");
                }

                @Override
                public void onMessage(String message) {
                    lastEventAt = System.currentTimeMillis();
                    // echo 关联回包（PLAN §12）：说说等带 echo 的 action 响应，命中即消费，不进业务链路
                    if (messageSender.tryHandleEcho(message)) {
                        return;
                    }
                    // 探活响应不交给业务处理器，避免污染消息链路
                    if (message.contains(PROBE_ECHO)) {
                        handleProbeResponse(message);
                        return;
                    }
                    messageHandler.handle(message);
                }

                @Override
                public void onClose(int code, String reason, boolean remote) {
                    log.warn("❌ 连接断开: code={} reason={} remote={}", code, reason, remote);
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

    /** 断线自动重连（指数退避防风暴，20s → 40s → 80s → 上限 5 分钟） */
    private void scheduleReconnect() {
        if (!reconnecting.compareAndSet(false, true)) {
            return;
        }
        Thread t = new Thread(() -> {
            long delay = 20_000;
            while (!Thread.currentThread().isInterrupted()) {
                try {
                    log.info("🔁 {} 秒后尝试重连 NapCat...", delay / 1000);
                    Thread.sleep(delay);
                    WebSocketClient old = client;
                    if (old != null) {
                        old.closeBlocking();
                    }
                    WebSocketClient fresh = buildClient();
                    client = fresh;
                    fresh.connect();
                    // onOpen 成功时会把 reconnecting 置回 false 并结束循环
                    long start = System.currentTimeMillis();
                    while (reconnecting.get()
                            && System.currentTimeMillis() - start < delay + 15_000) {
                        Thread.sleep(500);
                        if (!reconnecting.get()) {
                            log.info("✅ NapCat 重连成功");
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

    /**
     * 主动探活：每 60 秒向 NapCat 发一次 get_status。
     * 相比旧版只看 isOpen()，这能发现两类隐蔽故障：
     * 1) TCP 还连着但服务端已不推事件（半死连接）—— 通过 lastEventAt 超时判定；
     * 2) 账号处于"假在线"（online=true 但实际掉线）—— 通过探活响应 retcode 判定。
     */
    @Scheduled(fixedDelay = PROBE_INTERVAL_MS, initialDelay = 15_000)
    public void probe() {
        WebSocketClient c = client;
        if (c == null || !c.isOpen()) {
            // 连接确实断了：交给原有的心跳/重连逻辑
            return;
        }
        long now = System.currentTimeMillis();

        // 1) 半死连接：太久没收到任何事件（含 NapCat 自带心跳），说明这条通道已经不通了
        long idle = now - lastEventAt;
        if (idle > STALE_EVENT_MS) {
            log.warn("🩺 探活发现通道静默 {} 秒（超过阈值 {} 秒），判定为半死连接，强制重连",
                    idle / 1000, STALE_EVENT_MS / 1000);
            forceReconnect();
            return;
        }

        // 2) 主动 ping：只发 get_status，不看返回值也至少能让通道保持活跃
        try {
            c.send("{\"action\":\"get_status\",\"params\":{},\"echo\":\"" + PROBE_ECHO + "\"}");
            log.debug("🩺 主动探活已发送");
        } catch (Exception e) {
            log.warn("🩺 探活发送失败，触发重连: {}", e.getMessage());
            forceReconnect();
        }
    }

    /**
     * 解析探活响应：判定账号真实在线状态（WS 开着 ≠ 账号在线）。
     * 判定结果写入发送出口的全局账号在线标志：离线期间 QQMessageSender 拒绝一切发送，
     * 探活确认恢复后自动放行——不再出现"账号已被风控踢下线还在往里灌消息"。
     */
    private void handleProbeResponse(String message) {
        if (probeSaysOnline(message)) {
            lastProbeOkAt = System.currentTimeMillis();
            if (messageSender.setAccountOnline(true)) {
                log.info("✅ 探活确认账号已恢复在线，恢复主动发送");
            }
            return;
        }
        log.warn("🩺 探活判定账号已离线/被风控: {}", message);
        if (messageSender.setAccountOnline(false)) {
            log.warn("🚫 已暂停一切主动发送，等待 NapCat 重新登录后探活自动恢复");
        }
    }

    /**
     * 纯函数：get_status 探活响应 → 账号是否在线。
     * retcode 非 0（登录失效等，如 1205）或 data.online=false 都判离线；
     * 解析失败/字段缺失时保守视为在线（不误伤，最多等下一次探活再判）。
     */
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

    /** 强制重连：先确保重连标志是空闲的，再走统一重连流程 */
    private void forceReconnect() {
        if (reconnecting.get()) {
            // 已有重连线程在跑，不重复启动
            return;
        }
        reconnecting.set(false);
        scheduleReconnect();
    }

    /** 兜底心跳：每5分钟检查连接状态，意外静默掉线时也能恢复 */
    @Scheduled(fixedDelay = 300_000, initialDelay = 300_000)
    public void healthCheck() {
        WebSocketClient c = client;
        if (c != null && !c.isOpen() && !reconnecting.get()) {
            log.warn("💓 心跳发现连接已断开，触发重连");
            reconnecting.set(false);
            scheduleReconnect();
        }
    }
}
