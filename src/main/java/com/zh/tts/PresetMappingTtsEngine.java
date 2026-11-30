package com.zh.tts;

import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 带情绪参数的语音引擎包装。
 *
 * <p>在调用真实引擎前按情绪换算参数，是为了把「情绪」这个业务概念
 * 挡在引擎实现之外，引擎本身只认识数值参数。
 */
@Slf4j
@Component
public class PresetMappingTtsEngine implements TtsEngine {

    private final TtsProperties tts;
    private final CloudApiTtsEngine cloud;
    private final LocalHttpTtsEngine local;

    public PresetMappingTtsEngine(TtsProperties tts,
                                  CloudApiTtsEngine cloud,
                                  LocalHttpTtsEngine local) {
        this.tts = tts;
        this.cloud = cloud;
        this.local = local;
    }

    @Override
    public String synthesize(TtsRequest request) {
        try {
            if (request == null || request.text() == null || request.text().isBlank()) {
                return null;
            }

            TtsParam merged = PresetMapping.merge(request.toParam(), request.emotion());

            TtsRequest delegated = new TtsRequest(
                    request.text(),
                    PresetMapping.normalizeEmotion(request.emotion()),
                    merged.voice(),
                    merged.speed(),
                    merged.pitch());

            log.info("[preset] emotion={} → speed={} pitch={} voice={}，委派 {}",
                    PresetMapping.normalizeEmotion(request.emotion()),
                    merged.speed(), merged.pitch(), merged.voice(), delegateName());

            return delegate().synthesize(delegated);
        } catch (Exception e) {
            log.warn("[preset] 映射/委派异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    TtsEngine delegate() {
        String d = tts.getPresetDelegate();
        return "local".equalsIgnoreCase(d == null ? "" : d.trim()) ? local : cloud;
    }

    private String delegateName() {
        return delegate() == local ? "local" : "cloud";
    }
}
