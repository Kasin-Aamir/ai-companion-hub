package com.zh.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.*;

/**
 * 真机协议验证（手动触发，默认套件不跑）：
 * <p>
 * {@code mvn -o test -Dtest=ToolLoopLiveTest -Dlive.check=true -DfailIfNoTests=false}
 * <p>
 * 验证对象是<b>真实模型</b>的 tool_calls 遵循度与协议往返（mock 覆盖不到的层）：
 * 决策调用 → 解析 → 执行（echo 探针工具）→ 回填 → 成稿。读 bot-config.json 的
 * apiUrl/model/key，仅消耗 2~4 次真实 API 调用。
 */
@EnabledIfSystemProperty(named = "live.check", matches = "true")
class ToolLoopLiveTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void realModelToolCallRoundTrip() throws Exception {
        Map<String, Object> cfg = loadConfig();
        String apiUrl = String.valueOf(cfg.get("apiUrl"));
        String model = String.valueOf(cfg.get("model"));
        String key = String.valueOf(cfg.get("zhipuKey"));
        assumeTrue(apiUrl != null && apiUrl.startsWith("http"), "apiUrl 无效，跳过真机验证");
        assumeTrue(key != null && !key.isBlank(), "未配置 zhipuKey，跳过真机验证");

        ToolRegistry registry = new ToolRegistry(null, null, null); // 跳过 @PostConstruct 默认注册
        registry.register(new ToolDefinition(
                "echo_probe",
                "把参数 text 原样返回，用于协议链路验证",
                schemaOfText(),
                (args, uid) -> {
                    return ToolResult.of("c1", "echo_probe", "echo:" + args.get("text"));
                }));

        ToolCallLoop loop = new ToolCallLoop(registry, 2, 5000, 600, 60_000, 3);

        List<Map<String, Object>> messages = new ArrayList<>();
        messages.add(Map.of("role", "system", "content", "你是协议测试助手。需要时调用 echo_probe 工具。"));

        // 场景一：模型应发起工具调用并基于结果成稿
        messages.add(Map.of("role", "user", "content", "请调用 echo_probe 工具，把 hello-agent-123 原样返回。"));
        String reply = loop.run((ms, m, tools) -> realCall(apiUrl, key, m, ms, tools),
                messages, model, 0L, java.util.concurrent.ForkJoinPool.commonPool());
        assertTrue(reply != null && reply.toLowerCase().contains("hello-agent-123"),
                "成稿应包含 echo 结果，实际: " + reply);
        System.out.println("✅ 场景一（工具往返）成稿: " + reply);

        // 场景二：模型直接收手——无 tool_calls 时单次调用返回文本
        List<Map<String, Object>> messages2 = new ArrayList<>();
        messages2.add(Map.of("role", "system", "content", "你是协议测试助手。" ));
        messages2.add(Map.of("role", "user", "content", "直接回复 OK 即可，不要调用任何工具。" ));
        String reply2 = loop.run((ms, m, tools) -> realCall(apiUrl, key, m, ms, tools),
                messages2, model, 0L, java.util.concurrent.ForkJoinPool.commonPool());
        assertNotNull(reply2);
        System.out.println("✅ 场景二（直接收手）成稿: " + reply2);
    }

    private static Map<String, Object> schemaOfText() {
        Map<String, Object> props = new LinkedHashMap<>();
        props.put("text", Map.of("type", "string"));
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", props);
        return schema;
    }

    private static Map<String, Object> realCall(String apiUrl, String key, String model,
                                               List<Map<String, Object>> messages,
                                               List<Map<String, Object>> tools) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("model", model);
        body.put("messages", messages);
        body.put("temperature", 0.2);
        if (tools != null && !tools.isEmpty()) {
            body.put("tools", tools);
        }
        String json = MAPPER.writeValueAsString(body);

        okhttp3.OkHttpClient client = new okhttp3.OkHttpClient.Builder()
                .connectTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS)
                .build();
        okhttp3.Request request = new okhttp3.Request.Builder()
                .url(apiUrl)
                .addHeader("Authorization", "Bearer " + key)
                .addHeader("Content-Type", "application/json")
                .post(okhttp3.RequestBody.create(json, okhttp3.MediaType.parse("application/json")))
                .build();
        try (okhttp3.Response response = client.newCall(request).execute()) {
            String respJson = response.body() != null ? response.body().string() : "";
            Map<?, ?> map = MAPPER.readValue(respJson, Map.class);
            assertNotNull(map.get("choices"), "API 返回缺 choices: " + respJson);
            List<?> choices = (List<?>) map.get("choices");
            Map<?, ?> first = (Map<?, ?>) choices.get(0);
            @SuppressWarnings("unchecked")
            Map<String, Object> message = (Map<String, Object>) new HashMap<>((Map<?, ?>) first.get("message"));
            Object tc = message.get("tool_calls");
            if (tc != null) {
                System.out.println("   🛠️ 模型发起 tool_calls: " + tc);
            } else {
                System.out.println("   ✍️ 模型直接返回文本");
            }
            return message;
        }
    }

    private static Map<String, Object> loadConfig() throws Exception {
        String override = System.getProperty("live.config");
        if (override != null && !override.isBlank()) {
            Path p = Path.of(override);
            assumeTrue(Files.exists(p), "配置文件不存在: " + override);
            return MAPPER.readValue(Files.readString(p), Map.class);
        }
        Path p = Path.of("bot-config.json");
        if (!Files.exists(p)) {
            return Map.of();
        }
        return MAPPER.readValue(Files.readString(p), Map.class);
    }
}
