package com.zh.agent.tool;

import java.util.Map;

/**
 * 一次工具调用的解析结果。
 *
 * <p>字段缺失时返回 null、参数非法时退化为空参数，是为了让不完整的历史消息
 * 也能被安全重放，而不是让整轮解析失败。
 */
public record ToolCall(String id, String name, Map<String, Object> arguments) {

    public static ToolCall fromMap(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) return null;
        Object fn = m.get("function");
        if (!(fn instanceof Map<?, ?> f)) return null;
        Object id = m.get("id");
        Object name = f.get("name");
        Object args = f.get("arguments");
        // 缺 id 无法把结果配回消息，缺 name 不知道调哪个工具，这种条目只能丢。
        if (id == null || name == null || args == null) return null;
        Map<String, Object> parsed = JsonArgs.parse(String.valueOf(args));
        if (parsed == null) {
            // 模型常给出截断的 JSON，退化成空参数，让它按缺参提示自行纠错。
            return new ToolCall(String.valueOf(id), String.valueOf(name), Map.of());
        }
        return new ToolCall(String.valueOf(id), String.valueOf(name), parsed);
    }

    public static String extractContent(Map<String, Object> message) {
        if (message == null) return null;
        Object c = message.get("content");
        if (c == null) return null;
        String s = String.valueOf(c);
        // 只有空白也算没有正文：循环会把它当回答返回，用户就收到一片空白。
        return s.isBlank() ? null : s;
    }
}
