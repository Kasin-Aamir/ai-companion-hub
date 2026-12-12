package com.zh.agent.tool;

import java.util.Map;

/**
 * 工具执行体的统一签名。
 *
 * <p>参数统一为 Map，是为了让不同工具共用同一套调度与超时逻辑，
 * 不必为每个工具单独适配调用协议。
 */
@FunctionalInterface
public interface ToolHandler {

    ToolResult execute(Map<String, Object> args, long userId) throws Exception;
}
