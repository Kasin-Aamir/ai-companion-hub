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

    /** Tavily 检索端点（ 外部地址可配） */
    private String tavilyApiUrl = "https://api.tavily.com/search";

    /** web_search 使用的引擎（search_std 0.01元/次 / search_pro 0.03元/次），作 Tavily 失败时的回落 */
    private String webSearchEngine = "search_std";
}
