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

/**
 * 工具注册表与故障隔离。
 *
 * <p>按工具名单独计失败次数并短期熔断，是为了让一个坏工具不至于拖垮整轮对话：
 * 它失败后其他工具仍可正常使用。
 */
@Slf4j
@Component
public class ToolRegistry {

    private final RagContextClient ragContext;
    private final TavilySearchClient tavilySearch;
    private final StateManager stateManager;

    // 固定注册顺序，导出的工具列表每次一致，上游提示缓存才可能命中。
    private final Map<String, ToolDefinition> tools = new LinkedHashMap<>();

    // 熔断状态只放内存：重启就该重新试探，落库反而会把坏状态带回来。
    private final Map<String, AtomicInteger> failCounts = new HashMap<>();
    private final Map<String, Long> openUntil = new HashMap<>();

    public ToolRegistry(RagContextClient ragContext, TavilySearchClient tavilySearch, StateManager stateManager) {
        this.ragContext = ragContext;
        this.tavilySearch = tavilySearch;
        this.stateManager = stateManager;
    }

    @PostConstruct
    void registerDefaults() {
        // 描述写清「什么时候该用」，模型挑工具主要看这句，含糊就会乱调。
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
                        // 查不到给错误结果而不是空串：模型看到明确失败才会换问法，
                        // 空串会被它当成「确实没有资料」直接作答。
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
                        // 状态取不到不算致命：转成错误结果，让模型换个话题继续，别中断整轮。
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
     * 执行本轮全部工具调用，返回与 calls 一一对应的结果。
     *
     * <p>并发加单工具限时：串行时网络耗时是叠加的，一个卡住的工具就能吃光整轮预算。
     */
    public List<ToolResult> executeBatch(List<ToolCall> calls, long userId,
                                         ExecutorService executor, long timeoutMs,
                                         long circuitCooldownMs, int circuitFailures) {
        List<ToolResult> results = new ArrayList<>(calls.size());

        // futures 只装真正提交了任务的调用，paired 按同样顺序记下对应的 call；
        // 被跳过的调用已经直接进了 results，所以两者靠下标对齐取结果才不会错配 id。
        List<CompletableFuture<ToolResult>> futures = new ArrayList<>(calls.size());
        List<ToolCall> paired = new ArrayList<>(calls.size());
        for (ToolCall call : calls) {
            ToolDefinition def = tools.get(call.name());
            if (def == null) {
                // 不抛异常：模型可能记错工具名，把「未知工具」回填过去，下一轮多半会改。
                results.add(ToolResult.ofError(call.id(), call.name(), "未知工具：" + call.name()));
                continue;
            }
            if (isCircuitOpen(call.name())) {
                // 熔断期直接拒掉、不进线程池，否则坏工具每轮都白占一个池位。
                results.add(ToolResult.ofError(call.id(), call.name(), "工具暂不可用（熔断中，稍后自动恢复）"));
                continue;
            }
            final ToolDefinition finalDef = def;
            futures.add(CompletableFuture.supplyAsync(() -> {
                try {
                    ToolResult r = finalDef.handler().execute(call.arguments(), userId);
                    // 以返回结果判定成败：工具自己给出 error 也算失败，只看有没有抛异常会漏计。
                    if (r.error()) {
                        noteFailure(call.name(), circuitFailures, circuitCooldownMs);
                    } else {
                        noteSuccess(call.name());
                    }
                    return r;
                } catch (Exception e) {
                    // 就地转成错误结果：异常冒泡出去会打断整轮工具循环。
                    noteFailure(call.name(), circuitFailures, circuitCooldownMs);
                    log.warn("工具 {} 执行异常: {}", call.name(), e.getMessage());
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
                // 必须 cancel(true)：超时的任务不打断就会继续占线程、继续打外部接口。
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

    private void noteFailure(String name, int circuitFailures, long circuitCooldownMs) {
        int n = failCounts.computeIfAbsent(name, k -> new AtomicInteger()).incrementAndGet();
        if (n >= circuitFailures) {
            openUntil.put(name, System.currentTimeMillis() + circuitCooldownMs);
            // 触发后清零：冷却结束重新累计，避免一次抖动把工具永久拉黑。
            failCounts.put(name, new AtomicInteger());
            log.warn("工具 {} 连续失败，熔断 {}ms", name, circuitCooldownMs);
        }
    }

    private void noteSuccess(String name) {
        // 成功即清零，偶发失败不该被攒到熔断阈值。
        failCounts.remove(name);
        openUntil.remove(name);
    }

    private String truncate(String content) {
        if (content == null) return "";
        // 600 字上限：整篇文档回填会挤掉历史对话，模型反而抓不住当前要回答的问题。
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
        // query_state 没有参数，但 properties 不能省：部分兼容接口缺这个字段直接报 400。
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<>());
        return schema;
    }
}
