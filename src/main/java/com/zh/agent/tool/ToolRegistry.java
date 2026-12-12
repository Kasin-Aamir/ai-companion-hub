package com.zh.agent.tool;

import com.zh.agent.service.RagContextClient;
import com.zh.agent.service.TavilySearchClient;
import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@Slf4j
@Component
public class ToolRegistry {

    private final RagContextClient ragContext;
    private final TavilySearchClient tavilySearch;
    private final StateManager stateManager;

    // LinkedHashMap 保证工具下发顺序稳定，模型看到的参数顺序不随构建过程漂移。
    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();
    // 熔断按工具名隔离：单个外部依赖失败不应波及其它可用工具。
    private final Map<String, AtomicInteger> failCounts = new HashMap<>();
    private final Map<String, Long> openUntil = new HashMap<>();

    public ToolRegistry(RagContextClient ragContext, TavilySearchClient tavilySearch, StateManager stateManager) {
        this.ragContext = ragContext;
        this.tavilySearch = tavilySearch;
        this.stateManager = stateManager;
    }

    /**
     * 注入内置工具。description 写给模型看，必须用"何时该调用"的措辞而非功能罗列，
     * 否则模型难以判断调用时机。
     */
    @PostConstruct
    void registerDefaults() {

        register(new ToolDefinition(
                "rag_search",
                "检索项目知识库（文档、规则、文章），回答事实类问题前先查；查不到就直说不知道",
                schema("question", "string", "要检索的问题", true),
                (args, userId) -> {
                    String question = str(args.get("question"));
                    if (question == null) {
                        return ToolResult.ofError("missing", "rag_search", "question 不能为空");
                    }
                    String block = ragContext.contextBlock(userId, question);
                    if (block == null || block.isBlank()) {
                        return ToolResult.ofError("missing", "rag_search", "知识库无相关结果");
                    }
                    return ToolResult.of("missing", "rag_search", block);
                }));

        register(new ToolDefinition(
                "query_state",
                "查询自己当前的拟人状态（认识天数、好感度、心情、最近话题），需要向主人交代状态时用",
                emptySchema(),
                (args, userId) -> {
                    try {
                        StateSnapshot s = stateManager.snapshot(userId);
                        return ToolResult.of("missing", "query_state",
                                "认识主人第 " + s.getDaysKnown() + " 天，好感度 " + s.getAffection()
                                        + "，今天心情 " + s.getMoodToday()
                                        + (s.getLastTopic() == null || s.getLastTopic().isBlank()
                                                ? "" : "，最近聊的是「" + s.getLastTopic() + "」"));
                    } catch (Exception e) {
                        return ToolResult.ofError("missing", "query_state", "状态查询失败：" + e.getMessage());
                    }
                }));

        register(new ToolDefinition(
                "web_search",
                "联网搜索实时信息（新闻、价格、天气类问题），时效性事实先搜再答",
                schema("query", "string", "搜索关键词", true),
                (args, userId) -> {
                    String query = str(args.get("query"));
                    if (query == null) {
                        return ToolResult.ofError("missing", "web_search", "query 不能为空");
                    }
                    String block = tavilySearch.searchBlock(query);
                    if (block == null || block.isBlank()) {
                        return ToolResult.ofError("missing", "web_search", "联网搜索无结果");
                    }
                    return ToolResult.of("missing", "web_search", block);
                }));
    }

    public void register(ToolDefinition def) {
        tools.put(def.name(), def);
    }

    public List<Map<String, Object>> openAiTools() {
        List<Map<String, Object>> out = new ArrayList<>(tools.size());
        for (ToolDefinition def : tools.values()) {
            out.add(def.openAiTool());
        }
        return out;
    }

    /**
     * 并行执行一批工具调用，返回顺序与入参一致。
     *
     * <p>工具之间无依赖关系，并发可显著压缩等待时间；但结果按 paired 列表顺序汇总，
     * 保证回填给模型时的 ToolResult 与 ToolCall 一一对应，不受完成先后影响。
     * 单个工具超时只取消它自己并计入熔断，不拖垮整批。
     */
    public List<ToolResult> executeBatch(List<ToolCall> calls, long userId,
                                         ExecutorService executor, long timeoutMs,
                                         long circuitCooldownMs, int circuitFailures) {
        List<ToolResult> results = new ArrayList<>(calls.size());

        List<CompletableFuture<ToolResult>> futures = new ArrayList<>(calls.size());
        List<ToolCall> paired = new ArrayList<>(calls.size());
        for (ToolCall call : calls) {
            ToolDefinition def = tools.get(call.name());
            if (def == null) {
                results.add(ToolResult.ofError(call.id(), call.name(), "未知工具：" + call.name()));
                continue;
            }
            if (isCircuitOpen(call.name())) {
                results.add(ToolResult.ofError(call.id(), call.name(), "工具暂不可用（熔断中，稍后自动恢复）"));
                continue;
            }
            final ToolDefinition finalDef = def;
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    ToolResult r = finalDef.handler().execute(call.arguments(), userId);
                    if (r.error()) {
                        noteFailure(call.name(), circuitFailures, circuitCooldownMs);
                    } else {
                        noteSuccess(call.name());
                    }
                    return r;
                } catch (Exception e) {
                    noteFailure(call.name(), circuitFailures, circuitCooldownMs);
                    log.warn(" 工具 {} 执行异常: {}", call.name(), e.getMessage());
                    return ToolResult.ofError(call.id(), call.name(), e.getClass().getSimpleName());
                }
            }, executor));
            paired.add(call);
        }
        for (int i = 0; i < futures.size(); i++) {
            ToolCall call = paired.get(i);
            try {
                ToolResult r = futures.get(i).get(timeoutMs, TimeUnit.MILLISECONDS);

                results.add(new ToolResult(call.id(), r.name(), truncate(r.content()), r.error()));
            } catch (Exception e) {
                futures.get(i).cancel(true);
                noteFailure(call.name(), circuitFailures, circuitCooldownMs);
                results.add(ToolResult.ofError(call.id(), call.name(), "执行超时"));
            }
        }
        return results;
    }

    private boolean isCircuitOpen(String name) {
        Long until = openUntil.get(name);
        return until != null && until > System.currentTimeMillis();
    }

    /**
     * 连续失败达到阈值时打开熔断，冷却期内直接拒绝调用，避免对故障依赖反复重试。
     * 熔断是每工具独立的，成功后立即清零计数并关闭。
     */
    private void noteFailure(String name, int circuitFailures, long circuitCooldownMs) {
        int n = failCounts.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
        if (n >= circuitFailures) {
            openUntil.put(name, System.currentTimeMillis() + circuitCooldownMs);
            failCounts.put(name, new AtomicInteger());
            log.warn(" 工具 {} 连续失败，熔断 {}ms", name, circuitCooldownMs);
        }
    }

    private void noteSuccess(String name) {
        failCounts.remove(name);
        openUntil.remove(name);
    }

    /**
     * 限制单个工具结果的长度，防止检索返回的大段文本挤占 LLM 上下文预算。
     * 超长时保留前缀并显式标注截断，让模型知道内容不完整。
     */
    private String truncate(String content) {
        if (content == null) return "";
        return content.length() > 600 ? content.substring(0, 600) + "…(结果过长已截断)" : content;
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o).trim();
    }

    private static Map<String, Object> schema(String property, String type, String description, boolean required) {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put(property, Map.of("type", type, "description", description));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        if (required) {
            schema.put("required", List.of(property));
        }
        return schema;
    }

    private static Map<String, Object> emptySchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<>());
        return schema;
    }
}
