package com.zh.agent.tool;

import java.util.List;
import java.util.Map;

/**
 * 模型调用的抽象。
 *
 * <p>抽成函数式接口是为了让工具循环可测：测试里传入假实现即可驱动多轮调用，
 * 不必真的打网络。
 */
@FunctionalInterface
public interface LlmCaller {

    Map<String, Object> complete(List<Map<String, Object>> messages, String model, List<Map<String, Object>> tools) throws Exception;
}
