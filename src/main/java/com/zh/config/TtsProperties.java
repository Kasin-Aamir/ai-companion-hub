package com.zh.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * TTS 三引擎配置（P5，PLAN §5.4 / §5.7）
 * <p>
 * <b>注意</b>：已删除原 {@code @PostConstruct} 里写死 {@code apiUrl = unifiedtts.com} 的代码
 * （PLAN §5.4 明确要求）。地址一律来自 {@code bot-config.json} 或本类默认值，
 * 本地开发填 {@code 127.0.0.1:<端口>}，服务器部署改填容器名/内网地址，代码零改动。
 */
@Data
@Component
@ConfigurationProperties(prefix = "tts")
public class TtsProperties {

    // ===== 路由 =====

    /** 引擎模式：cloud | local | preset（运行时可热切换，PLAN §5.7） */
    private String mode = "cloud";

    /** 通用超时（毫秒）。PLAN §0.2 约定 TTS 特例 15s：合成与音频下载各自适用 */
    private int timeoutMs = 15000;

    /** 响应体积上限（字节），PLAN §0.2 约定 5MB */
    private long maxBytes = 5 * 1024 * 1024;

    // ===== CloudApiTtsEngine =====

    /** 云端聚合 API Key */
    private String apiKey = "";

    /** 云端合成接口地址（原 apiUrl，保留同名以兼容旧 bot-config.json） */
    private String apiUrl = "";

    /** 云端默认音色 */
    private String voice = "zh-CN-XiaoyiNeural";

    /** 云端模型名（UnifiedTTS 形态为 edge-tts） */
    private String model = "edge-tts";

    // ===== LocalHttpTtsEngine =====

    /** 本地 HTTP 地址（Gradio / GPT-SoVITS），如 http://127.0.0.1:9880 */
    private String localUrl = "";

    /** 本地默认音色：GPT-SoVITS 下指的是参考音频的<b>绝对路径</b> */
    private String localVoice = "";

    /**
     * 参考音频里说的原话（GPT-SoVITS 的 {@code prompt_text}）。
     * <p>
     * 留空则使用 {@code LocalHttpTtsEngine.DEFAULT_PROMPT_TEXT}。
     * 换参考音频时用它覆盖，就不必改代码：后台「本地参考文本」{@code ttsLocalPrompt}
     * （或 Spring 配置 {@code tts.local-prompt-text}）。
     */
    private String localPromptText = "";

    /**
     * 本地参考音频预设池（情绪 → 参考音频映射，2026-11-06）。
     * <p>
     * 字符串化 JSON 数组，每项 {@code {name, voice, prompt, emotions}}；{@code emotions}
     * 为逗号分隔情绪标签（如 {@code "happy,veryhappy"}）。合成时按情绪命中预设的
     * 参考音频与台词，没命中回落 {@link #localVoice}/{@link #localPromptText}。
     * 保持字符串形态：{@code /api/admin/save} 签名是 {@code Map<String,String>}（铁律②），
     * 解析交给 full 构建的 {@code TtsLocalPresets}（lite 版不消费，恒走默认音色）。
     */
    private String localPresets = "";

    // ===== PresetMappingTtsEngine（装饰器）=====

    /** preset 模式下真正执行合成的引擎：cloud | local */
    private String presetDelegate = "cloud";

    /**
     * 云端 Key 是否已配置（调用方防呆用，语义等同旧 generateVoice 的检查）。
     */
    public boolean hasCloudKey() {
        return apiKey != null && !apiKey.isBlank();
    }
}
