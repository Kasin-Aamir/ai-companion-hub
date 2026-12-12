package com.zh.agent.tool;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Map;

/**
 * 工具参数的宽松解析。
 *
 * <p>模型偶尔给出非法 JSON，这里失败即返回 null 而不是抛异常，
 * 让调用方按「无参数」继续执行，避免一次格式错误就中断整轮工具调用。
 */
final class JsonArgs {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonArgs() {}

    static Map<String, Object> parse(String json) {
        if (json == null || json.isBlank()) return null;
        try {
            Object v = MAPPER.readValue(json, Object.class);
            // 数组或标量当参数会把工具带偏，一律按「没有参数」处理。
            if (!(v instanceof Map<?, ?> m)) return null;
            @SuppressWarnings("unchecked")
            Map<String, Object> out = (Map<String, Object>) m;
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
