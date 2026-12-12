package com.zh.agent.tool;

import java.util.Map;

@FunctionalInterface
public interface ToolHandler {

    ToolResult execute(Map<String, Object> args, long userId) throws Exception;
}
