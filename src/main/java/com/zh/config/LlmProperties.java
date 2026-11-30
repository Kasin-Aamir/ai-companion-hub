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

    private String visionModel = "glm-4v-flash";

    private boolean webSearchEnabled = true;

    private String tavilyKey = "";

    private String tavilyApiUrl = "https://api.tavily.com/search";

    private String webSearchEngine = "search_std";
}
