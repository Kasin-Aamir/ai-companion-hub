package com.zh.agent.tool;

import java.util.Map;
import java.util.HashMap;

/**
 * 工具的声明式定义。
 *
 * <p>把「给模型看的 schema」和「本地执行逻辑」绑在一起，注册时只写一份，
 * 避免声明与实现不一致。
 */
public record ToolDefinition(String name, String description, Map<String, Object> parameters, ToolHandler handler) {

    public Map<String, Object> openAiTool() {
        Map<String, Object> fn = new HashMap<>();
        fn.put("name", name);
        fn.put("description", description);
        fn.put("parameters", parameters);
        Map<String, Object> tool = new HashMap<>();
        tool.put("type", "function");
        tool.put("function", fn);
        return tool;
    }
}
