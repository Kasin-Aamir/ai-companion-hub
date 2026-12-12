package com.zh.agent.tool;

import java.util.Map;
import java.util.HashMap;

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
