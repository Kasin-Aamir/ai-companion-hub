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
 * 统一消息发送出口。
 * <p>
 * 背景：NapCat 断线重连后 WebSocketClient 会被替换成新实例，
 * 任何"持有旧实例"的组件（定时任务 / HTTP 报警接口）发送消息都会
 * 发到已关闭的连接上而静默失败。
 * <p>
 * 因此规定：任何组件都不直接持有 WebSocketClient，
 * 一律通过本类发送；NapCatClient 在建连/重连时调用 register() 刷新引用。
 */
@Slf4j
@Component
public class QQMessageSender {

    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * 当前可用连接；由 NapCatClient 在建连/重连时刷新（volatile 保证跨线程可见）
     */
    private volatile WebSocketClient current;

    /**
     * 账号在线状态（2026-11-10 风控假在线修复）：WS 连接开着 ≠ QQ 账号在线。
     * 账号被风控/踢下线时 NapCat 的 WS 依然连着，消息会全部静默丢失——
     * 所以发送前除了看连接，还要看这里。由 NapCatClient 每 60s 的 get_status
     * 探活刷新；离线期间一律拒绝发送，探活确认恢复后自动放行。
     * 初始值 true：启动后不等首探（首探 15s 内就到），避免刚启动的发送被误拦。
     */
    private volatile boolean accountOnline = true;

    /** 离线拦截日志限频：离线期间调用方（如提醒 30s 重试）会反复撞闸，防刷屏 */
    private volatile long lastOfflineLogAt = 0L;

    /** 主动通道整轮跳过日志限频（skipIfOffline 用） */
    private volatile long lastSkipLogAt = 0L;

    /**
     * 建连或重连后由 NapCatClient 调用，更新发送出口持有的连接
     */
    public void register(WebSocketClient client) {
        this.current = client;
    }

    /**
     * 探活刷新账号在线状态。
     *
     * @return 状态是否发生翻转（调用方据此打一条"进入离线/恢复在线"日志）
     */
    public boolean setAccountOnline(boolean online) {
        if (this.accountOnline == online) {
            return false;
        }
        this.accountOnline = online;
        return true;
    }

    /** 账号是否在线（探活判定；与 WS 连接状态是两回事） */
    public boolean isAccountOnline() {
        return accountOnline;
    }

    /**
     * 是否具备发送条件：WS 连接在位 <b>且</b> 账号在线（未被风控/踢下线）
     */
    public boolean isReady() {
        WebSocketClient c = current;
        return c != null && c.isOpen() && accountOnline;
    }

    /**
     * 主动通道统一闸门：WS 断开或账号离线时返回 true，调用方应整轮跳过
     * （不调 LLM、不发送、不消耗重试次数），恢复后自动继续。
     * 日志每分钟至多一条，避免掉线期间刷屏。
     */
    public boolean skipIfOffline(String task) {
        if (isReady()) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastSkipLogAt > 60_000L) {
            lastSkipLogAt = now;
            log.warn("📡 {} 因账号离线/连接断开整轮跳过（恢复后自动继续）", task);
        }
        return true;
    }

    /**
     * 账号离线（风控/被踢）时的统一拦截。
     *
     * @return true = 已拦截（调用方应视为发送失败，走各自补偿/降级）
     */
    private boolean offlineBlocked() {
        if (accountOnline) {
            return false;
        }
        long now = System.currentTimeMillis();
        if (now - lastOfflineLogAt > 60_000L) {
            lastOfflineLogAt = now;
            log.warn("🚫 账号离线/风控中，暂停一切主动发送（探活确认恢复后自动放行）");
        }
        return true;
    }

    /**
     * 发送私聊消息。
     *
     * @return true  = 已投递
     * false = 连接不可用或发送异常（消息被丢弃，调用方可据此做补偿）
     */
    public boolean sendPrivate(long userId, String message) {
        return doSend("send_private_msg", "user_id", userId, userId, message);
    }

    /**
     * 发送群聊消息。
     *
     * @return true  = 已投递
     * false = 连接不可用或发送异常（消息被丢弃，调用方可据此做补偿）
     */
    public boolean sendGroup(long groupId, String message) {
        return doSend("send_group_msg", "group_id", groupId, groupId, message);
    }

    /**
     * 发送私聊语音。
     * <p>
     * 🚨 必须用「消息段数组」形态，不能用 CQ 字符串：实测 NapCat 收到
     * {@code [CQ:record,file=base64://...]} 会直接回 retcode 1200「文件消息缺少参数」，
     * 而 {@code [{"type":"record","data":{"file":"base64://..."}}]} 能正常转 silk 发出。
     *
     * @param audioBase64 音频文件的 base64（不含 {@code base64://} 前缀）
     * @return false = 连接不可用（调用方应降级发纯文本）
     */
    public boolean sendPrivateRecord(long userId, String audioBase64) {
        return doSendSegments("send_private_msg", "user_id", userId, userId, recordMessage(audioBase64));
    }

    /** 发送群聊语音，形态同 {@link #sendPrivateRecord(long, String)} */
    public boolean sendGroupRecord(long groupId, String audioBase64) {
        return doSendSegments("send_group_msg", "group_id", groupId, groupId, recordMessage(audioBase64));
    }

    /**
     * 发送私聊语音（file:// 快速路径，2026-11-05）：NapCat 与本程序共享文件系统时，
     * 直接给文件 URI 免掉 base64 的多份内存拷贝。前提是 napcatFileProtocol=true。
     */
    public boolean sendPrivateRecordFile(long userId, String audioFilePath) {
        return doSendSegments("send_private_msg", "user_id", userId, userId, recordMessageFile(audioFilePath));
    }

    /** 发送群聊语音（file:// 快速路径），形态同 {@link #sendPrivateRecordFile(long, String)} */
    public boolean sendGroupRecordFile(long groupId, String audioFilePath) {
        return doSendSegments("send_group_msg", "group_id", groupId, groupId, recordMessageFile(audioFilePath));
    }

    /** 语音消息段：[{"type":"record","data":{"file":"base64://<音频>"}}] */
    static ArrayNode recordMessage(String audioBase64) {
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        ObjectNode seg = arr.addObject();
        seg.put("type", "record");
        seg.putObject("data").put("file", "base64://" + audioBase64);
        return arr;
    }

    /**
     * 语音消息段（file:// 形态）：[{"type":"record","data":{"file":"file:///D:/..."}}]。
     * 🚨 必须手拼三斜杠 + canonicalPath（File.toURI 的单斜杠形态 NapCat 解析不了，
     * 2026-11-06 实锤静默丢弃），与 MessageHandler.toNapcatFileUri 同规则。
     */
    private static ArrayNode recordMessageFile(String audioFilePath) {
        ArrayNode arr = JsonNodeFactory.instance.arrayNode();
        ObjectNode seg = arr.addObject();
        seg.put("type", "record");
        seg.putObject("data").put("file", toNapcatFileUri(audioFilePath));
        return arr;
    }

    /** 绝对路径 → NapCat 认的 file:/// 三斜杠 URI；构建失败返回 null（调用方降级 base64） */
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

    // ===== echo 关联调用（PLAN §12：说说等需要拿到回包的 action）=====

    private final EchoRegistry echoRegistry = new EchoRegistry();
    private final AtomicLong echoSeq = new AtomicLong();

    /**
     * 发起一个需要拿到回包的 OneBot action（如 send_qzone_msg）。
     * <p>
     * 请求带递增 echo，回包由 {@link #tryHandleEcho(String)} 交付到返回的 future；
     * 超时由 future.orTimeout 保证，超时/完成后自动清理注册表。
     *
     * @return 失败（连接不可用 / 发送异常 / 超时）时 future 异常完成，调用方降级
     */
    public CompletableFuture<ObjectNode> callAction(String action, ObjectNode params, long timeoutMs) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            return CompletableFuture.failedFuture(new IllegalStateException("NapCat 连接不可用"));
        }
        if (offlineBlocked()) {
            return CompletableFuture.failedFuture(new IllegalStateException("账号离线/风控中，暂停发送"));
        }
        String echo = "call-" + echoSeq.incrementAndGet();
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

    /**
     * NapCatClient.onMessage 最先调用：命中 echo 注册表返回 true（该消息已被消费，
     * 不再交给业务消息链路）；事件推送 / 探活响应等一律返回 false。
     */
    public boolean tryHandleEcho(String raw) {
        return echoRegistry.tryComplete(raw);
    }

    /** 以消息段数组形态投递（仅语音用得上，其余仍走 CQ 字符串） */
    private boolean doSendSegments(String action, String idField, long idValue, long targetId, ArrayNode message) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            log.warn("📤 NapCat 连接不可用，丢弃发往 {} 的语音（将降级纯文本）", targetId);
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
            log.info("📤 发送语音给 {}: base64 {} 字符", targetId, audioBase64Length(message));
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

    /**
     * send_private_msg / send_group_msg 的公共投递逻辑。
     *
     * @param action   NapCat action 名
     * @param idField  参数字段名（user_id / group_id）
     * @param targetId 接收方（日志用）
     */
    private boolean doSend(String action, String idField, long idValue, long targetId, String message) {
        WebSocketClient client = current;
        if (client == null || !client.isOpen()) {
            log.warn("📤 NapCat 连接不可用，丢弃发往 {} 的消息: {}", targetId, message);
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
            log.info("📤 发送消息给 {}: {}", targetId, previewForLog(message));
            return true;
        } catch (Exception e) {
            log.error("发送消息失败", e);
            return false;
        }
    }

    /**
     * 日志预览（2026-12-02 加固）：
     * ① 原实现 {@code message.substring(0, 50)} 可能切在代理对中间，产生乱码字符；
     * ② 长文本（如 LLM 一次性输出几百字）每条都全量进 info 日志，20MB×7 轮转很快就顶满。
     * 统一截到 80 字符，并按码点边界回退，避免劈开 emoji。
     */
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
        // 不劈开代理对：高位代理结尾时回退一位
        if (Character.isHighSurrogate(message.charAt(cut - 1))) {
            cut--;
        }
        return message.substring(0, cut) + "…" + (hasBase64 ? "[base64 已省略]" : "[已截断]");
    }
}
