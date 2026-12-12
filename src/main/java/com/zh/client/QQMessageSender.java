package com.zh.client;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;
import org.java_websocket.client.WebSocketClient;
import org.springframework.stereotype.Component;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 出站消息的统一出口。
 *
 * <p>所有发送都经过这里，是为了在账号离线时统一短路：
 * 离线期间直接跳过并限频记日志，避免每条消息都打一次失败请求。
 */
@Slf4j
@Component
public class QQMessageSender {

    private final ObjectMapper mapper = new ObjectMapper();

    private volatile WebSocketClient current;

    private volatile boolean accountOnline = true;

    private volatile long lastOfflineLogAt = 0L;

    private volatile long lastSkipLogAt = 0L;

    public void register(WebSocketClient client) {
        this.current = client;
    }

    public boolean setAccountOnline(boolean online) {
        if (this.accountOnline == online) {
            return false;
        }
        this.accountOnline = online;
        return true;
    }

    public boolean isAccountOnline() {
        return accountOnline;
    }

    public boolean isReady() {
        WebSocketClient c = current;
        return c != null && c.isOpen() && accountOnline;
    }

    public boolean skipIfOffline(String task) {
        if (isReady()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastSkipLogAt > 60_000L) {
            lastSkipLogAt = now;
            log.warn("{} 因账号离线/连接断开整轮跳过（恢复后自动继续）", task);
        }
        return true;
    }

    private boolean offlineBlocked() {
        if (accountOnline) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastOfflineLogAt > 60_000L) {
            lastOfflineLogAt = now;
            log.warn("账号离线/风控中，暂停一切主动发送（探活确认恢复后自动放行）");
        }
        return true;
    }

    public boolean sendPrivate(long userId, String message) {
        return doSend("send_private_msg", "user_id", userId, userId, message);
    }

    public boolean sendGroup(long groupId, String message) {
        return doSend("send_group_msg", "group_id", groupId, groupId, message);
    }

    public boolean sendPrivateRecord(long userId, String audioBase64) {
        return doSendSegments("send_private_msg", "user_id", userId, userId, recordMessage(audioBase64));
    }

    public boolean sendGroupRecord(long groupId, String audioBase64) {
        return doSendSegments("send_group_msg", "group_id", groupId, groupId, recordMessage(audioBase64));
    }

    public boolean sendPrivateRecordFile(long userId, String audioFilePath) {
        return doSendSegments("send_private_msg", "user_id", userId, userId, recordMessageFile(audioFilePath));
    }

    public boolean sendGroupRecordFile(long groupId, String audioFilePath) {
        return doSendSegments("send_group_msg", "group_id", groupId, groupId, recordMessageFile(audioFilePath));
    }

    static ArrayNode recordMessage(String audioBase64) {
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        ObjectNode seg = arr.addObject();
        seg.put("type", "record");
        seg.putObject("data").put("file", "base64://" + audioBase64);
        return arr;
    }

    private static ArrayNode recordMessageFile(String audioFilePath) {
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        ObjectNode seg = arr.addObject();
        seg.put("type", "record");
        seg.putObject("data").put("file", toNapcatFileUri(audioFilePath));
        return arr;
    }

    public static String toNapcatFileUri(String filePath) {
        if (filePath == null || filePath.isBlank()) return null;
        try {
            String canon = new java.io.File(filePath).getCanonicalPath().replace('\\', '/');
            if (!canon.matches("[A-Za-z]:/.*")) return null;
            return "file:///" + canon;
        } catch (Exception e) {
            return null;
        }
    }

    private final EchoRegistry echoRegistry = new EchoRegistry();
    private final AtomicLong echoSeq = new AtomicLong();

    public CompletableFuture<ObjectNode> callAction(String action, ObjectNode params, long timeoutMs) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            return CompletableFuture.failedFuture(new IllegalStateException("NapCat 连接不可用"));
        }
        if (offlineBlocked()) {
            return CompletableFuture.failedFuture(new IllegalStateException("账号离线/风控中，暂停发送"));
        }
        String echo = "call-" + echoSeq.incrementAndGet();
        // 请求与响应只靠 echo 关联：没有它，并发调用时拿到的是谁的结果都说不清。
        CompletableFuture<ObjectNode> future = echoRegistry.register(echo);
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("action", action);
            node.set("params", params);
            node.put("echo", echo);
            client.send(node.toString());
        } catch (Exception e) {
            echoRegistry.remove(echo);
            return CompletableFuture.failedFuture(e);
        }
        return future.orTimeout(timeoutMs, TimeUnit.MILLISECONDS)
                .whenComplete((r, e) -> echoRegistry.remove(echo));
    }

    public boolean tryHandleEcho(String raw) {
        return echoRegistry.tryComplete(raw);
    }

    private boolean doSendSegments(String action, String idField, long idValue, long targetId, ArrayNode message) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            log.warn("NapCat 连接不可用，丢弃发往 {} 的语音（将降级纯文本）", targetId);
            return false;
        }
        if (offlineBlocked()) {
            return false;
        }
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("action", action);
            ObjectNode params = node.putObject("params");
            params.put(idField, idValue);
            params.set("message", message);
            client.send(node.toString());
            log.info("发送语音给 {}: base64 {} 字符", targetId, audioBase64Length(message));
            return true;
        } catch (Exception e) {
            log.error("发送语音失败", e);
            return false;
        }
    }

    private static int audioBase64Length(ArrayNode message) {
        try {
            String file = message.get(0).get("data").get("file").asText();
            return Math.max(0, file.length() - "base64://".length());
        } catch (Exception e) {
            return 0;
        }
    }

    private boolean doSend(String action, String idField, long idValue, long targetId, String message) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            log.warn("NapCat 连接不可用，丢弃发往 {} 的消息: {}", targetId, message);
            return false;
        }
        if (offlineBlocked()) {
            return false;
        }
        try {
            ObjectNode node = mapper.createObjectNode();
            node.put("action", action);
            ObjectNode params = node.putObject("params");
            params.put(idField, idValue);
            params.put("message", message);
            client.send(node.toString());
            log.info("发送消息给 {}: {}", targetId, previewForLog(message));
            return true;
        } catch (Exception e) {
            log.error("发送消息失败", e);
            return false;
        }
    }

    static String previewForLog(String message) {
        if (message == null) {
            return "";
        }
        boolean hasBase64 = message.contains("base64://");
        int limit = hasBase64 ? 50 : 80;
        if (message.length() <= limit) {
            return message;
        }
        int cut = limit;

        if (Character.isHighSurrogate(message.charAt(cut - 1))) {
            cut--;
        }
        return message.substring(0, cut) + "…" + (hasBase64 ? "[base64 已省略]" : "[已截断]");
    }
}
