package com.zh.tts;

import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 预设映射 TTS 引擎（P5，PLAN §5.2）——<b>装饰器，自身不产生音频</b>
 * <p>
 * 职责只有两件：
 * <ol>
 *   <li>把 {@code emotion} 翻译成 {@code (speed, pitch)} 预设（见 {@link PresetMapping}）；</li>
 *   <li>把合并后的参数（模型显式值 > 情绪预设）委派给 {@code ttsPresetDelegate} 指定的引擎执行。</li>
 * </ol>
 * 这是 PLAN §10-8 的定稿实现方式，避免"preset 模式还要自己实现一遍合成"的重复。
 * <p>
 * 失败沿用引擎契约：委派引擎返回 null 即返回 null，本类不额外抛异常。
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

            // ① 情绪 → 预设（未知情绪回落 daily，PLAN §10-12）
            // ② 模型显式值覆盖预设（PLAN §5.3 优先级）
            TtsParam merged = PresetMapping.merge(request.toParam(), request.emotion());

            TtsRequest delegated = new TtsRequest(
                    request.text(),
                    PresetMapping.normalizeEmotion(request.emotion()),
                    merged.voice(),
                    merged.speed(),
                    merged.pitch());

            log.info("🎛️ [preset] emotion={} → speed={} pitch={} voice={}，委派 {}",
                    PresetMapping.normalizeEmotion(request.emotion()),
                    merged.speed(), merged.pitch(), merged.voice(), delegateName());

            return delegate().synthesize(delegated);
        } catch (Exception e) {
            log.warn("🎛️ [preset] 映射/委派异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    /** 委派目标：ttsPresetDelegate = cloud | local（缺省 cloud） */
    TtsEngine delegate() {
        String d = tts.getPresetDelegate();
        return "local".equalsIgnoreCase(d == null ? "" : d.trim()) ? local : cloud;
    }

    private String delegateName() {
        return delegate() == local ? "local" : "cloud";
    }
}
