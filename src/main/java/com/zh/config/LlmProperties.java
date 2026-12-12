package com.zh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 大模型相关配置。
 *
 * <p>统一以 llm 为前缀绑定，是为了让任意 OpenAI 兼容服务都能通过改配置接入，
 * 不必改代码。
 */
@Data
@Component
@ConfigurationProperties(prefix = "llm")
public class LlmProperties {

    private String apiKey = "";

    private String apiUrl = "";

    private String model = "";

    // 识图模型：留空则图片消息降级为纯文本处理，不再走视觉接口。
    private String visionModel = "";

    private boolean webSearchEnabled = true;

    // Tavily 的 key：空着就直接跳过联网检索，不发请求也不报错。
    private String tavilyKey = "";

    private String tavilyApiUrl = "https://api.tavily.com/search";

    // 云厂商 search 工具的引擎标识，部分服务商按它区分索引。
    private String webSearchEngine = "search_std";

    private boolean toolLoopEnabled = true;

    // 工具循环预算：最多几轮、单工具超时、单条结果回填上限。
    private int toolLoopMaxRounds = 2;

    private long toolLoopToolTimeoutMs = 3000;

    private int toolLoopResultMaxChars = 600;

    // 熔断参数：连续失败多少次后暂停该工具多久。
    private long toolLoopCircuitCooldownMs = 60000;

    private int toolLoopCircuitFailures = 3;
}
