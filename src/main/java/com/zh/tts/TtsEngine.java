package com.zh.tts;

/**
 * TTS 引擎接口（P5，PLAN §5.2）
 * <p>
 * 三个实现：{@code CloudApiTtsEngine}（云端聚合 API）、{@code LocalHttpTtsEngine}（本地 Gradio /
 * GPT-SoVITS）、{@code PresetMappingTtsEngine}（情绪 → 参数的装饰器，自身不产音频）。
 * <p>
 * <b>契约（死命令，PLAN §5.8）</b>：实现类**永不抛异常**。任何失败（未配置 / 超时 / 非 2xx /
 * 空响应 / 下载失败 / 内部异常）统一返回 {@code null}，由调用方降级发纯文本。
 * 这样 {@link TtsService} 与 {@code MessageHandler} 无需再包 try-catch。
 */
public interface TtsEngine {

    /**
     * 合成语音。
     *
     * @param request 合成请求（文本 + 情绪 + 合并后的参数）
     * @return 本地音频文件**绝对路径**（正斜杠分隔）；失败返回 {@code null}，绝不抛异常
     */
    String synthesize(TtsRequest request);
}
