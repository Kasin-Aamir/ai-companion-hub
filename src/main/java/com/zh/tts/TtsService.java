package com.zh.tts;

import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * 语音合成的调度与降级。
 *
 * <p>按引擎优先级依次尝试，全部失败则回落为空语音参数，让调用方自动改发纯文本，
 * 保证「发语音」这个增强动作永远不会阻断消息发送。
 */
@Slf4j
@Service
public class TtsService {

    private final TtsProperties tts;
    private final CloudApiTtsEngine cloud;
    private final LocalHttpTtsEngine local;
    private final PresetMappingTtsEngine preset;

    public TtsService(TtsProperties tts,
                      CloudApiTtsEngine cloud,
                      LocalHttpTtsEngine local,
                      PresetMappingTtsEngine preset) {
        this.tts = tts;
        this.cloud = cloud;
        this.local = local;
        this.preset = preset;
    }

    public String synthesize(String text, TtsParam explicit, String emotion) {
        try {
            String clean = prepareText(text);
            if (clean.isEmpty()) {
                return null;
            }
            if (tts.getMaxBytes() <= 0) {
                log.warn("TTS 体积上限配置非法，按默认 5MB 处理");
            }

            TtsParam param = explicit == null ? TtsParam.EMPTY : explicit;
            TtsEngine engine = route();
            TtsRequest request = TtsRequest.of(clean, emotion, param);

            String path = engine.synthesize(request);
            if (path == null) {
                log.info("[{}] 语音合成失败，降级发纯文本", tts.getMode());
            } else {
                log.info("[{}] 语音合成成功: {}", tts.getMode(), path);
            }
            return path;
        } catch (Exception e) {

            log.warn("TTS 合成异常，降级发纯文本: {}", e.getMessage());
            return null;
        }
    }

    public String synthesize(String text) {
        return synthesize(text, TtsParam.EMPTY, null);
    }

    TtsEngine route() {
        String mode = tts.getMode() == null ? "" : tts.getMode().trim().toLowerCase();
        return switch (mode) {
            case "local" -> local;
            case "preset" -> preset;
            default -> cloud;
        };
    }

    static String prepareText(String text) {
        if (text == null) {
            return "";
        }
        String clean = text.replaceAll("\\[.*?]", "").replace("|", "，").trim();
        clean = clean.replace("！", "！！")
                .replace("?", "？？")
                .replace("哼，", "哼~，")
                .replace("哼", "哼~")
                .replace("切，", "切~~，");
        return clean;
    }
}
