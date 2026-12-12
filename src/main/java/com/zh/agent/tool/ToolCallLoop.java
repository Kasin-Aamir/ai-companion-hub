package com.zh.agent.tool;

import lombok.extern.slf4j.Slf4j;

import java.util.*;
import java.util.concurrent.ExecutorService;

/**
 * 工具调用的多轮循环。
 *
 * <p>循环必须有硬上限并在预算耗尽时移除 tools，否则模型可能持续追加工具调用，
 * 把一次对话拖到超时。
 */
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
        // 轮数配成 0 或负数时一次模型调用都不会发，表现是「机器人不回话」，构造期就夹住。
        this.maxRounds = Math.max(1, maxRounds);
        this.toolTimeoutMs = toolTimeoutMs;
        this.resultMaxChars = resultMaxChars;
        this.circuitCooldownMs = circuitCooldownMs;
        this.circuitFailures = circuitFailures;
    }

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
                // 既没有工具也没有正文，说明上游已经异常；重试只会空转，交给上层降级。
                throw new IllegalStateException("模型返回空内容且无工具调用");
            }
            log.info("第 {} 轮工具调用: {}", round + 1, calls.stream().map(c -> c.name()).toList());
            List<ToolResult> results = registry.executeBatch(calls, userId, executor, toolTimeoutMs,
                    circuitCooldownMs, circuitFailures);
            appendToolMessages(messages, results);

            if (round + 1 >= maxRounds) {
                // 预算用尽：不带 tools 再问一次，模型无法继续调用，只能基于已有结果收尾。
                log.info("轮数预算用尽，收尾调用");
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
                    // 单条坏消息只跳过：整轮丢弃会让模型得不到任何反馈，反而更容易重复犯错。
                    log.warn("tool_calls 条目解析失败，跳过");
                }
            }
        }
        return out;
    }

    private static void appendToolMessages(List<Map<String, Object>> messages, List<ToolResult> results) {
        for (ToolResult r : results) {
            Map<String, Object> toolMsg = new HashMap<>();
            toolMsg.put("role", "tool");
            // tool_call_id 是模型把结果对回请求的唯一线索，漏了它就等于白跑一次工具。
            toolMsg.put("tool_call_id", r.callId());
            // 空内容补空串：部分兼容接口对 null 直接报参数错误，整轮就断在这里。
            toolMsg.put("content", r.content() == null ? "" : r.content());
            messages.add(toolMsg);
        }
    }
}
