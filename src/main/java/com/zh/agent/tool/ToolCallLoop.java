package com.zh.agent.tool;

import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ExecutorService;

@Slf4j
public class ToolCallLoop {

    private final ToolRegistry registry;
    private final int maxRounds;
    private final long toolTimeoutMs;
    private final int resultMaxChars;
    private final long circuitCooldownMs;
    private final int circuitFailures;

    public ToolCallLoop(ToolRegistry registry, int maxRounds, long toolTimeoutMs, int resultMaxChars,
                        long circuitCooldownMs, int circuitFailures) {
        this.registry = registry;
        // 至少允许一轮，配置为 0 或负数时不能让循环直接跳过模型调用。
        this.maxRounds = Math.max(1, maxRounds);
        this.toolTimeoutMs = toolTimeoutMs;
        this.resultMaxChars = resultMaxChars;
        this.circuitCooldownMs = circuitCooldownMs;
        this.circuitFailures = circuitFailures;
    }

    /**
     * 有界工具循环：模型每轮可发起多个工具调用，结果回填后继续，直到模型直接作答或用尽轮数。
     *
     * <p>必须设轮数上限，否则模型可能无限追加工具调用拖住整条对话链路。
     * 预算用尽时做一次不带 tools 的收尾调用——去掉工具后模型没有继续调用的选项，
     * 只能基于已有结果给出文本答复，保证链路必然收敛。
     */
    public String run(LlmCaller caller, List<Map<String, Object>> messages, String model, long userId,
                      ExecutorService executor) throws Exception {
        for (int round = 0; ; round++) {
            Map<String, Object> msg = caller.complete(messages, model, registry.openAiTools());
            List<ToolCall> calls = parseCalls(msg);
            if (calls.isEmpty()) {

                String content = ToolCall.extractContent(msg);
                if (content != null) {
                    return content;
                }
                throw new IllegalStateException("模型返回空内容且无工具调用");
            }
            log.info(" 第 {} 轮工具调用: {}", round + 1, calls.stream().map(c -> c.name()).toList());
            List<ToolResult> results = registry.executeBatch(calls, userId, executor, toolTimeoutMs,
                    circuitCooldownMs, circuitFailures);
            appendToolMessages(messages, results);

            if (round + 1 >= maxRounds) {

                log.info(" 轮数预算用尽，收尾调用");
                Map<String, Object> finalMsg = caller.complete(messages, model, null);
                String content = ToolCall.extractContent(finalMsg);
                if (content != null) {
                    return content;
                }
                throw new IllegalStateException("收尾调用返回空内容");
            }
        }
    }

    private static List<ToolCall> parseCalls(Map<String, Object> msg) {
        List<ToolCall> out = new ArrayList<>();
        Object raw = msg.get("tool_calls");
        if (raw instanceof List<?> list) {
            for (Object o : list) {
                ToolCall c = ToolCall.fromMap(o);
                if (c != null) {
                    out.add(c);
                } else {
                    log.warn(" tool_calls 条目解析失败，跳过");
                }
            }
        }
        return out;
    }

    private static void appendToolMessages(List<Map<String, Object>> messages, List<ToolResult> results) {
        for (ToolResult r : results) {
            Map<String, Object> toolMsg = new HashMap<>();
            toolMsg.put("role", "tool");
            toolMsg.put("tool_call_id", r.callId());
            toolMsg.put("content", r.content() == null ? "" : r.content());
            messages.add(toolMsg);
        }
    }
}
