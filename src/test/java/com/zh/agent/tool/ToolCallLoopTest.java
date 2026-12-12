package com.zh.agent.tool;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ToolCallLoop 有界循环单测（脚本化 LLM 回放，不依赖 HTTP/Redis/Spring）：
 * 单轮并行 / 多轮依赖 / 参数解析兜底 / 轮数预算收尾 / 工具超时 / 连续失败熔断 / 结果截断。
 */
class ToolCallLoopTest {

    private static final long USER = 42L;

    private ToolRegistry registry;
    private ScriptedCaller caller;
    private ToolCallLoop loop;
    private final List<Map<String, Object>> messages = new ArrayList<>();

    /** 记录每次 LLM 调用：看到的 messages 与下发的 tools */
    static class Invocation {
        final List<Map<String, Object>> messages;
        final List<Map<String, Object>> tools;

        Invocation(List<Map<String, Object>> messages, List<Map<String, Object>> tools) {
            this.messages = messages;
            this.tools = tools;
        }
    }

    /** 脚本化 LLM：按队列回放固定响应，调用序列留档供断言 */
    static class ScriptedCaller implements LlmCaller {
        private final Queue<Map<String, Object>> responses = new ArrayDeque<>();
        final List<Invocation> invocations = new ArrayList<>();

        @Override
        public Map<String, Object> complete(List<Map<String, Object>> msgs, String model,
                                            List<Map<String, Object>> tools) {
            invocations.add(new Invocation(new ArrayList<>(msgs), tools));
            Map<String, Object> next = responses.poll();
            if (next == null) throw new IllegalStateException("脚本回放耗尽");
            return next;
        }

        void enqueue(Map<String, Object> msg) {
            responses.add(msg);
        }
    }

    @BeforeEach
    void setUp() {
        registry = new ToolRegistry(null, null, null); // 测试不走 @PostConstruct 默认注册
        caller = new ScriptedCaller();
        messages.add(Map.of("role", "system", "content", "sys"));
        messages.add(Map.of("role", "user", "content", "hi"));
    }

    private void register(String name, ToolHandler handler) {
        registry.register(new ToolDefinition(name, "test tool " + name,
                Map.of("type", "object", "properties", Map.of()), handler));
    }

    private static Map<String, Object> toolCallMsg(String id, String name, String argsJson) {
        Map<String, Object> fn = new HashMap<>();
        fn.put("name", name);
        fn.put("arguments", argsJson);
        Map<String, Object> tc = new HashMap<>();
        tc.put("id", id);
        tc.put("type", "function");
        tc.put("function", fn);
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("content", null);
        msg.put("tool_calls", List.of(tc));
        return msg;
    }

    private static Map<String, Object> textMsg(String text) {
        Map<String, Object> msg = new HashMap<>();
        msg.put("role", "assistant");
        msg.put("content", text);
        return msg;
    }

    private String run(int maxRounds) throws Exception {
        loop = new ToolCallLoop(registry, maxRounds, 3000, 600, 60_000, 3);
        return loop.run(caller, messages, "test-model", USER, ForkJoinPool.commonPool());
    }

    @Test
    @DisplayName("单轮并行：一条消息里两个无依赖工具都执行，然后成稿")
    void singleRoundParallel() throws Exception {
        AtomicInteger a = new AtomicInteger();
        AtomicInteger b = new AtomicInteger();
        register("tool_a", (args, uid) -> ToolResult.of("c1", "tool_a", "A" + a.incrementAndGet()));
        register("tool_b", (args, uid) -> ToolResult.of("c2", "tool_b", "B" + b.incrementAndGet()));

        // OpenAI 语义：一条 assistant 消息可携带多个 tool_calls（本轮两个无依赖调用并行执行）
        Map<String, Object> twoCalls = new HashMap<>();
        twoCalls.put("role", "assistant");
        twoCalls.put("content", null);
        twoCalls.put("tool_calls", List.of(
                toolCallEntry("call_1", "tool_a", "{}"),
                toolCallEntry("call_2", "tool_b", "{}")));
        caller.enqueue(twoCalls);
        caller.enqueue(textMsg("final reply"));

        String reply = run(2);

        assertEquals("final reply", reply);
        assertEquals(1, a.get());
        assertEquals(1, b.get());
        assertEquals(2, caller.invocations.size());
        // 两个 tool 消息都回填了
        List<Map<String, Object>> toolMsgs = messages.stream()
                .filter(m -> "tool".equals(m.get("role"))).toList();
        assertEquals(2, toolMsgs.size());
        assertTrue(toolMsgs.stream().anyMatch(m -> "A1".equals(m.get("content"))));
        assertTrue(toolMsgs.stream().anyMatch(m -> "B1".equals(m.get("content"))));
    }

    private static Map<String, Object> toolCallEntry(String id, String name, String argsJson) {
        Map<String, Object> fn = new HashMap<>();
        fn.put("name", name);
        fn.put("arguments", argsJson);
        Map<String, Object> tc = new HashMap<>();
        tc.put("id", id);
        tc.put("type", "function");
        tc.put("function", fn);
        return tc;
    }

    @Test
    @DisplayName("多轮依赖：第二轮工具参数依赖第一轮结果")
    void multiRoundDependency() throws Exception {
        List<Map<String, Object>> seenArgs = new ArrayList<>();
        register("lookup", (args, uid) -> {
            seenArgs.add(args);
            return ToolResult.of("c1", "lookup", "value=" + args.get("key"));
        });

        caller.enqueue(toolCallMsg("call_1", "lookup", "{\"key\":\"k1\"}"));
        caller.enqueue(toolCallMsg("call_2", "lookup", "{\"key\":\"k2\"}"));
        caller.enqueue(textMsg("done"));

        // 第二轮 handler 收到的参数来自模型（脚本模拟模型看到第一轮结果后的调用）
        String reply = run(3);

        assertEquals("done", reply);
        assertEquals(2, seenArgs.size());
        assertEquals("k1", seenArgs.get(0).get("key"));
        assertEquals("k2", seenArgs.get(1).get("key"));
        assertEquals(3, caller.invocations.size());
        // 第二轮调用前，messages 里已有第一轮 tool 结果
        Invocation second = caller.invocations.get(1);
        assertTrue(second.messages.stream().anyMatch(m -> "tool".equals(m.get("role"))
                && "value=k1".equals(m.get("content"))));
    }

    @Test
    @DisplayName("参数解析失败：回填错误结果，循环继续，模型重试成功")
    void parseFailureRecovery() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        register("rag_search", (args, uid) -> {
            calls.incrementAndGet();
            Object q = args.get("question");
            if (q == null) {
                return ToolResult.ofError("c1", "rag_search", "question 不能为空");
            }
            return ToolResult.of("c1", "rag_search", "知识库命中：" + q);
        });

        // 第一轮 arguments 是非法 JSON → 解析层置空参数 → handler 回错误结果
        caller.enqueue(toolCallMsg("call_1", "rag_search", "{not-json"));
        caller.enqueue(toolCallMsg("call_2", "rag_search", "{\"question\":\"部署端口\"}"));
        caller.enqueue(textMsg("端口是 8080"));

        String reply = run(3);

        assertEquals("端口是 8080", reply);
        assertEquals(2, calls.get());
        // 第一轮回填的是错误提示，第二轮成功
        List<Map<String, Object>> toolMsgs = messages.stream()
                .filter(m -> "tool".equals(m.get("role"))).toList();
        assertEquals(2, toolMsgs.size());
        assertTrue(toolMsgs.get(0).get("content").toString().contains("question 不能为空"));
        assertEquals("知识库命中：部署端口", toolMsgs.get(1).get("content"));
    }

    @Test
    @DisplayName("轮数预算用尽：收尾调用不带 tools，让模型基于已有信息作答")
    void roundBudgetExhausted() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        register("always", (args, uid) -> ToolResult.of("c1", "always", "r" + calls.incrementAndGet()));

        caller.enqueue(toolCallMsg("call_1", "always", "{}"));
        caller.enqueue(toolCallMsg("call_2", "always", "{}"));
        caller.enqueue(textMsg("基于已有信息收尾"));

        String reply = run(2); // 上限 2 轮

        assertEquals("基于已有信息收尾", reply);
        assertEquals(3, caller.invocations.size());
        // 收尾调用不带 tools（null）
        assertNull(caller.invocations.get(2).tools);
        // 前两轮带 tools
        assertFalse(caller.invocations.get(0).tools.isEmpty());
        assertFalse(caller.invocations.get(1).tools.isEmpty());
        assertEquals(2, calls.get());
    }

    @Test
    @DisplayName("工具超时：记错误结果回填，模型下一轮改道成稿")
    void toolTimeout() throws Exception {
        register("slow", (args, uid) -> {
            try {
                Thread.sleep(2000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return ToolResult.of("c1", "slow", "late");
        });

        caller.enqueue(toolCallMsg("call_1", "slow", "{}"));
        caller.enqueue(textMsg("不等了，直接说"));

        loop = new ToolCallLoop(registry, 2, 100, 600, 60_000, 3); // 100ms 预算
        String reply = loop.run(caller, messages, "test-model", USER, ForkJoinPool.commonPool());

        assertEquals("不等了，直接说", reply);
        List<Map<String, Object>> toolMsgs = messages.stream()
                .filter(m -> "tool".equals(m.get("role"))).toList();
        assertEquals(1, toolMsgs.size());
        assertTrue(toolMsgs.get(0).get("content").toString().contains("执行超时"));
    }

    @Test
    @DisplayName("连续失败熔断：三次失败后工具进入冷却，不再发起执行")
    void circuitBreaker() throws Exception {
        AtomicInteger executions = new AtomicInteger();
        register("flaky", (args, uid) -> {
            executions.incrementAndGet();
            throw new IllegalStateException("boom");
        });

        // 三次失败 → 熔断打开（三轮工具调用后收尾）
        caller.enqueue(toolCallMsg("call_0", "flaky", "{}"));
        caller.enqueue(toolCallMsg("call_1", "flaky", "{}"));
        caller.enqueue(toolCallMsg("call_2", "flaky", "{}"));
        caller.enqueue(textMsg("fallback 2"));
        String reply = run(3);
        assertEquals("fallback 2", reply);
        assertEquals(3, executions.get());

        // 熔断已开：第四次调用不再执行 handler，直接错误结果
        caller.enqueue(toolCallMsg("call_3", "flaky", "{}"));
        caller.enqueue(textMsg("熔断生效"));
        reply = run(2);
        assertEquals("熔断生效", reply);
        assertEquals(3, executions.get(), "熔断期内不应再执行 handler");
        List<Map<String, Object>> toolMsgs = messages.stream()
                .filter(m -> "tool".equals(m.get("role"))
                        && m.get("content").toString().contains("熔断中")).toList();
        assertEquals(1, toolMsgs.size());
    }

    @Test
    @DisplayName("结果截断：超预算的工具结果回填前截断")
    void resultTruncation() throws Exception {
        String huge = "x".repeat(2000);
        register("verbose", (args, uid) -> ToolResult.of("c1", "verbose", huge));

        caller.enqueue(toolCallMsg("call_1", "verbose", "{}"));
        caller.enqueue(textMsg("ok"));

        loop = new ToolCallLoop(registry, 2, 3000, 600, 60_000, 3);
        String reply = loop.run(caller, messages, "test-model", USER, ForkJoinPool.commonPool());

        assertEquals("ok", reply);
        List<Map<String, Object>> toolMsgs = messages.stream()
                .filter(m -> "tool".equals(m.get("role"))).toList();
        String content = toolMsgs.get(0).get("content").toString();
        assertTrue(content.length() <= 600 + "…(结果过长已截断)".length());
        assertTrue(content.contains("已截断"));
    }

    @Test
    @DisplayName("模型直接收手：无 tool_calls 时与普通调用行为一致，单次调用返回文本")
    void modelHandsOffImmediately() throws Exception {
        register("unused", (args, uid) -> ToolResult.of("c1", "unused", "never"));

        caller.enqueue(textMsg("普通回复"));

        String reply = run(2);

        assertEquals("普通回复", reply);
        assertEquals(1, caller.invocations.size());
        // 带了 tools 但模型没用——行为与普通调用一致
        assertFalse(caller.invocations.get(0).tools.isEmpty());
        assertTrue(messages.stream().noneMatch(m -> "tool".equals(m.get("role"))));
    }
}
