package com.zh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * LLM 配置（OpenAI 兼容 Chat Completions）
 */
@Data
@Component
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    /** API Key（务必通过环境变量注入，不要写死在代码里） */
    private String apiKey = "";

    /** Chat Completions 接口地址 */
    private String apiUrl = "";

    /** 文本模型 */
    private String model = "";

    /** 视觉模型 */
    private String visionModel = "";

    /** 联网搜索总开关（RAG）：开启后时效类问题先检索再回答 */
    private boolean webSearchEnabled = true;

    /** Tavily API Key（免费档 1000 次/月）；留空则不启用 Tavily，回落 LLM web_search */
    private String tavilyKey = "";

    /** Tavily 检索端点（外部地址可配） */
    private String tavilyApiUrl = "https://api.tavily.com/search";

    /** web_search 使用的引擎（search_std 0.01元/次 / search_pro 0.03元/次），作 Tavily 失败时的回落 */
    private String webSearchEngine = "search_std";

    /** 工具循环总开关：开启后普通对话路径带 tools 走有界循环；模型不发 tool_calls 时行为与普通调用一致 */
    private boolean toolLoopEnabled = true;

    /** 工具循环轮数上限（含首轮决策）；用尽后做最后一次不带 tools 的收尾调用 */
    private int toolLoopMaxRounds = 2;

    /** 单工具执行超时预算（毫秒）；超时记错误结果，模型可改道 */
    private long toolLoopToolTimeoutMs = 3000;

    /** 单个工具结果回填前的字符预算，防止结果挤占上下文 */
    private int toolLoopResultMaxChars = 600;

    /** 工具连续失败 N 次后熔断冷却时长（毫秒） */
    private long toolLoopCircuitCooldownMs = 60000;

    /** 工具连续失败几次触发熔断 */
    private int toolLoopCircuitFailures = 3;
}
