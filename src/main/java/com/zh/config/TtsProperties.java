package com.zh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 语音合成配置。
 *
 * <p>把模式、超时与体积上限集中定义，是因为这些值同时影响可用性与资源占用，
 * 调整时需要一处可查。
 */
@Data
@Component
@ConfigurationProperties(prefix = "tts")
public class TtsProperties {

    private String mode = "cloud";

    private int timeoutMs = 15000;

    private long maxBytes = 5 * 1024 * 1024;

    private String apiKey = "";

    private String apiUrl = "";

    private String voice = "zh-CN-XiaoyiNeural";

    private String model = "edge-tts";

    private String localUrl = "";

    private String localVoice = "";

    private String localPromptText = "";

    private String localPresets = "";

    private String presetDelegate = "cloud";

    public boolean hasCloudKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
