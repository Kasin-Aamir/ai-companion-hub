package com.zh.agent.tool;

import java.util.List;
import java.util.Map;

/**
 * 把 LLM 调用抽象成接缝，工具循环才能用脚本化回放做单测，不必打真实模型。
 */
@FunctionalInterface
public interface LlmCaller {

    Map<String, Object> complete(List<Map<String, Object>> messages, String model, List<Map<String, Object>> tools) throws Exception;
}
