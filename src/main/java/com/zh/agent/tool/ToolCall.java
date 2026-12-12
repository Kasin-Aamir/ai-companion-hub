package com.zh.agent.tool;

import java.util.Map;

public record ToolCall(String id, String name, Map<String, Object> arguments) {

    public static ToolCall fromMap(Object raw) {
        if (!(raw instanceof Map<?, ?> m)) return null;
        Object fn = m.get("function");
        if (!(fn instanceof Map<?, ?> f)) return null;
        Object id = m.get("id");
        Object name = f.get("name");
        Object args = f.get("arguments");
        if (id == null || name == null || args == null) return null;
        Map<String, Object> parsed = JsonArgs.parse(String.valueOf(args));
        if (parsed == null) {
            // 模型生成的 arguments 常出现非法 JSON；不丢弃这次调用，用空参数让工具自己报错回填，
            // 模型能根据错误自行重试，比整条链路抛异常更符合有界循环的设计。
            return new ToolCall(String.valueOf(id), String.valueOf(name), Map.of());
        }
        return new ToolCall(String.valueOf(id), String.valueOf(name), parsed);
    }

    public static String extractContent(Map<String, Object> message) {
        if (message == null) return null;
        Object c = message.get("content");
        if (c == null) return null;
        String s = String.valueOf(c);
        return s.isBlank() ? null : s;
    }
}
