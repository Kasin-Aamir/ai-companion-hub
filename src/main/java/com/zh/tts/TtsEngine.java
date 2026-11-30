package com.zh.tts;

/**
 * 语音合成的引擎抽象。
 *
 * <p>本地与云端实现共用同一接口，是为了让上层按配置切换引擎时不必改调用代码，
 * 也让不可用时的降级只发生在一处。
 */
public interface TtsEngine {

    String synthesize(TtsRequest request);
}
