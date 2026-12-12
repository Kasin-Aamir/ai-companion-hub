package com.zh.agent.tool;

public record ToolResult(String callId, String name, String content, boolean error) {

    public static ToolResult of(String callId, String name, String content) {
        return new ToolResult(callId, name, content, false);
    }

    /**
     * 错误也作为正常结果回填给模型，而不是抛异常中断循环；
     * error 标记让执行器据此累计熔断计数。
     */
    public static ToolResult ofError(String callId, String name, String message) {
        return new ToolResult(callId, name, "（工具执行失败：" + message + "）", true);
    }
}
