package com.zh.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

/**
 * 请求与响应的关联表。
 *
 * <p>WebSocket 是双向异步的，靠 echo 字段把回调与发起方配对，
 * 超时未配对的条目会被清理，避免长期占用内存。
 */
public class EchoRegistry {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final ConcurrentHashMap<String, CompletableFuture<ObjectNode>> pending = new ConcurrentHashMap<>();

    public CompletableFuture<ObjectNode> register(String echo) {
        CompletableFuture<ObjectNode> future = new CompletableFuture<>();
        pending.put(echo, future);
        return future;
    }

    public boolean tryComplete(String raw) {
        if (raw == null || !raw.contains("\"echo\"")) {
            return false;
        }
        try {
            JsonNode node = MAPPER.readTree(raw);

            JsonNode echoNode = node.path("echo");
            if (!node.isObject() || echoNode.isMissingNode() || echoNode.asText("").isEmpty()) {
                return false;
            }

            CompletableFuture<ObjectNode> future = pending.remove(echoNode.asText());
            if (future == null) {
                return false;
            }
            future.complete((ObjectNode) node);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public void remove(String echo) {
        pending.remove(echo);
    }

    public int pendingCount() {
        return pending.size();
    }
}
