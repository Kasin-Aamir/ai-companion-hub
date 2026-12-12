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

    // cloud（云接口）/ preset（本地预设音色）/ local（本地零样本引擎）。
    private String mode = "cloud";

    // 单次合成超时：超时直接回落纯文本，不让语音把整轮回复拖住。
    private int timeoutMs = 15000;

    // 音频体积上限，超过即放弃：异常大的返回会把磁盘写满。
    private long maxBytes = 5 * 1024 * 1024;

    private String apiKey = "";

    private String apiUrl = "";

    private String voice = "zh-CN-XiaoyiNeural";

    private String model = "edge-tts";

    private String localUrl = "";

    // 本地引擎的音色名与参考音频对应的文本，零样本合成需要两者配对。
    private String localVoice = "";

    private String localPromptText = "";

    // 情绪到参考音频的映射，逗号分隔；命中不到就用 presetDelegate 兜底。
    private String localPresets = "";

    private String presetDelegate = "cloud";

    public boolean hasCloudKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
