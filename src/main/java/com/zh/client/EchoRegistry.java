package com.zh.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * OneBot action 的 echo 关联回包注册表（PLAN §12）。
 * <p>
 * 背景：{@link QQMessageSender} 原有发送是"发后即忘"，但发说说（{@code send_qzone_msg}）
 * 需要拿到回包才知道成败。OneBot 协议规定：请求带 {@code echo} 字段时，响应原样带回该字段，
 * 据此把回包和请求配对。
 * <p>
 * 本类只做三件事：注册、按回包原文完成 future、移除。超时由调用方用
 * {@code future.orTimeout(...)} 挂上，超时/完成后统一 {@link #remove(String)} 清理。
 * <p>
 * 纯逻辑类（铁律⑤）：无 IO、无 Spring 依赖，配 {@code EchoRegistryTest}。
 */
public class EchoRegistry {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ConcurrentHashMap<String, CompletableFuture<ObjectNode>> pending = new ConcurrentHashMap<>();

    /**
     * 注册一个待回包的 echo，返回用于等待结果的 future。
     * 同名 echo 重复注册会顶掉旧的（调用方用递增序号，正常不会发生）。
     */
    public CompletableFuture<ObjectNode> register(String echo) {
        CompletableFuture<ObjectNode> future = new CompletableFuture<>();
        pending.put(echo, future);
        return future;
    }

    /**
     * 尝试把一条 WS 原文当作 action 回包完成注册表中的 future。
     *
     * @return true = 命中注册表并已交付（调用方不要再把它交给业务消息链路）；
     *         false = 不是回包（无 echo 字段 / echo 未注册，如事件推送、探活响应）
     */
    public boolean tryComplete(String raw) {
        if (raw == null || !raw.contains("\"echo\"")) {
            return false;
        }
        try {
            JsonNode node = MAPPER.readTree(raw);
            // 只认顶层 echo 字段：事件推送正文里出现 "echo" 字样不会误命中
            JsonNode echoNode = node.path("echo");
            if (!node.isObject() || echoNode.isMissingNode() || echoNode.asText("").isEmpty()) {
                return false;
            }
            // 交付即移除：一条回包只配对一次；超时路径由 callAction 的 whenComplete 兜底清理
            CompletableFuture<ObjectNode> future = pending.remove(echoNode.asText());
            if (future == null) {
                return false;
            }
            future.complete((ObjectNode) node);
            return true;
        } catch (Exception e) {
            return false; // 非 JSON 一律不认
        }
    }

    /** 回包到达 / 超时 / 发送失败后清理挂起项 */
    public void remove(String echo) {
        pending.remove(echo);
    }

    /** 当前挂起数（测试/排查用） */
    public int pendingCount() {
        return pending.size();
    }
}
