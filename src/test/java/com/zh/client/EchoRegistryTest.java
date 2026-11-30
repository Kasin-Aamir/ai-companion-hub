package com.zh.client;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EchoRegistry 单元测试（PLAN §12，铁律⑤）：echo 关联注册表，纯逻辑不依赖 WS/Spring。
 */
class EchoRegistryTest {

    @Test
    @DisplayName("注册后回包命中：future 被完成并携带完整响应，tryComplete 返回 true")
    void completeRegistered() throws Exception {
        EchoRegistry registry = new EchoRegistry();
        CompletableFuture<ObjectNode> future = registry.register("call-1");

        assertTrue(registry.tryComplete("{\"status\":\"ok\",\"retcode\":0,\"echo\":\"call-1\"}"));
        ObjectNode resp = future.get(1, TimeUnit.SECONDS);
        assertEquals(0, resp.path("retcode").asInt());
        assertEquals("call-1", resp.path("echo").asText());
        assertEquals(0, registry.pendingCount());
    }

    @Test
    @DisplayName("未注册 / 无 echo / 非 JSON / echo 为空：一律返回 false 且不误伤")
    void ignoreNonEchoMessages() {
        EchoRegistry registry = new EchoRegistry();
        registry.register("call-1");

        // 事件推送（无顶层 echo，正文里出现 "echo" 字样也不能误命中）
        assertFalse(registry.tryComplete("{\"post_type\":\"message\",\"raw_message\":\"echo test\"}"));
        // 探活响应（未注册的 echo）
        assertFalse(registry.tryComplete("{\"status\":\"ok\",\"retcode\":0,\"echo\":\"__probe_status__\"}"));
        // 非 JSON
        assertFalse(registry.tryComplete("hello"));
        // null / 空串
        assertFalse(registry.tryComplete(null));
        assertFalse(registry.tryComplete(""));
        // echo 为空字符串
        assertFalse(registry.tryComplete("{\"retcode\":0,\"echo\":\"\"}"));
        // 注册表里的 future 未被误完成
        assertEquals(1, registry.pendingCount());
    }

    @Test
    @DisplayName("remove 清理挂起项；已移除的 echo 再来回包返回 false")
    void removeCancels() {
        EchoRegistry registry = new EchoRegistry();
        registry.register("call-2");
        registry.remove("call-2");

        assertEquals(0, registry.pendingCount());
        assertFalse(registry.tryComplete("{\"retcode\":0,\"echo\":\"call-2\"}"));
    }

    @Test
    @DisplayName("同名 echo 重复注册：新 future 生效（调用方用递增序号，防御性语义）")
    void duplicateRegisterReplaces() {
        EchoRegistry registry = new EchoRegistry();
        CompletableFuture<ObjectNode> first = registry.register("call-3");
        CompletableFuture<ObjectNode> second = registry.register("call-3");

        assertTrue(registry.tryComplete("{\"retcode\":0,\"echo\":\"call-3\"}"));
        assertTrue(second.isDone());
        assertFalse(first.isDone(), "旧 future 保持未完成，由调用方超时回收");
    }
}
