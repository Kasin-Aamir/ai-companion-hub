package com.zh.agent.tool;

/**
 * 工具执行结果的统一包装。
 *
 * <p>错误也作为正常结果回填给模型，让模型能自行纠错重试，
 * 而不是让异常直接中断循环。
 */
public record ToolResult(String callId, String name, String content, boolean error) {

    public static ToolResult of(String callId, String name, String content) {
        return new ToolResult(callId, name, content, false);
    }

    public static ToolResult ofError(String callId, String name, String message) {
        // 加前缀让模型分辨「工具报错」和「查到的事实」，否则它会把错误当资料复述出去。
        return new ToolResult(callId, name, "（工具执行失败：" + message + "）", true);
    }
}
