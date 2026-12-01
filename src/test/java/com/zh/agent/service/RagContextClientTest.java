package com.zh.agent.service;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RAG 客户端的降级契约：关闭、无命中、5xx、空上下文都必须返回 null，
 * 由 AIService 回落普通对话（铁律①：功能降级必须有死命令）。
 */
class RagContextClientTest {

    private HttpServer server;
    private final AtomicInteger requests = new AtomicInteger();

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
            server = null;
        }
    }

    private String start(int status, String body,
                         AtomicReference<String> requestBody,
                         AtomicReference<String> tokenHeader) throws Exception {
        requests.set(0);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/retrieval/context", exchange -> {
            requests.incrementAndGet();
            if (requestBody != null) {
                requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            }
            if (tokenHeader != null) {
                tokenHeader.set(exchange.getRequestHeaders().getFirst("X-RAG-Token"));
            }
            byte[] out = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, out.length);
            exchange.getResponseBody().write(out);
            exchange.close();
        });
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private RagContextClient client(String base, String token, long timeoutMs) {
        return new RagContextClient(true, base, token, timeoutMs, 5, 1500, 3, 60_000);
    }

    @Test
    void returnsContextAndForwardsUserAndToken() throws Exception {
        AtomicReference<String> body = new AtomicReference<>();
        AtomicReference<String> token = new AtomicReference<>();
        String base = start(200, "{\"context\":\"知识库片段\"}", body, token);

        assertEquals("知识库片段", client(base, "secret-token", 2000).contextBlock(42L, "许愿内容多少字"));
        assertTrue(body.get().contains("\"user_id\":\"42\""), body.get());
        assertEquals("secret-token", token.get());
    }

    @Test
    void emptyContextReturnsNull() throws Exception {
        assertNull(client(start(200, "{\"context\":\"\"}", null, null), "", 2000)
                .contextBlock(1L, "无关问题"));
    }

    @Test
    void serverErrorFallsBackToNull() throws Exception {
        assertNull(client(start(500, "{\"detail\":\"boom\"}", null, null), "", 2000)
                .contextBlock(1L, "任意问题"));
    }

    @Test
    void disabledClientNeverCalls() {
        RagContextClient disabled = new RagContextClient(false, "http://127.0.0.1:1", "",
                200, 5, 500, 3, 60_000);
        assertNull(disabled.contextBlock(1L, "任意问题"));
        assertEquals(0, requests.get());
    }

    @Test
    void circuitBreakerStopsCallingAfterThreshold() throws Exception {
        RagContextClient client = client(start(500, "{\"detail\":\"down\"}", null, null), "", 500);

        assertNull(client.contextBlock(1L, "q"));
        assertNull(client.contextBlock(1L, "q"));
        assertNull(client.contextBlock(1L, "q"));
        assertEquals(3, requests.get());

        // 熔断窗口内直接跳过，不再发起连接
        assertNull(client.contextBlock(1L, "q"));
        assertEquals(3, requests.get());
    }
}
