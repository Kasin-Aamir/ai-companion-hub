package com.zh.tts;

import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * TTS 统一入口（P5，PLAN §5.4）
 * <p>
 * 按 {@code ttsMode} 路由到三个引擎之一，并统一负责：
 * <ul>
 *   <li><b>文本清洗</b>：剥离残留 {@code [标签]}、把分段竖线 {@code |} 转逗号、给语气词加波浪号（沿用原
 *       {@code AIService.generateVoice} 的处理，集中一处避免各引擎重复）；</li>
 *   <li><b>降级（死命令，PLAN §5.8）</b>：未配置 / 超时 / 非 2xx / 空响应 / 引擎抛异常 → 返回 {@code null}，
 *       调用方发纯文本。全程不抛异常、不重试、不阻塞。</li>
 * </ul>
 * 本类不做参数映射（那是 {@link PresetMappingTtsEngine} 的活），只做路由与兜底。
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

    /**
     * 合成语音（完整入口）。
     *
     * @param text     待合成文本（可含 [标签] / |，内部会清洗）
     * @param explicit 模型显式语音参数，可为 null
     * @param emotion  情绪标签（回复标签或 mood_today），可为 null
     * @return 本地音频绝对路径；任何失败返回 null
     */
    public String synthesize(String text, TtsParam explicit, String emotion) {
        try {
            String clean = prepareText(text);
            if (clean.isEmpty()) {
                return null;
            }
            if (tts.getMaxBytes() <= 0) {
                log.warn("🎙️ TTS 体积上限配置非法，按默认 5MB 处理");
            }

            TtsParam param = explicit == null ? TtsParam.EMPTY : explicit;
            TtsEngine engine = route();
            TtsRequest request = TtsRequest.of(clean, emotion, param);

            String path = engine.synthesize(request);
            if (path == null) {
                log.info("🎙️ [{}] 语音合成失败，降级发纯文本", tts.getMode());
            } else {
                log.info("🎙️ [{}] 语音合成成功: {}", tts.getMode(), path);
            }
            return path;
        } catch (Exception e) {
            // 双保险：引擎契约已保证不抛，这里兜住路由层自己的异常
            log.warn("🎙️ TTS 合成异常，降级发纯文本: {}", e.getMessage());
            return null;
        }
    }

    /** 便捷入口：无显式参数、无情绪（沿用旧 {@code generateVoice(String)} 语义） */
    public String synthesize(String text) {
        return synthesize(text, TtsParam.EMPTY, null);
    }

    /**
     * 按 {@code ttsMode} 选引擎。未知值按 {@code cloud} 处理（与默认值一致，避免配置写错就彻底没声音）。
     */
    TtsEngine route() {
        String mode = tts.getMode() == null ? "" : tts.getMode().trim().toLowerCase();
        return switch (mode) {
            case "local" -> local;
            case "preset" -> preset;
            default -> cloud;
        };
    }

    /**
     * 文本清洗（沿用原 generateVoice 的规则，集中在此处）：
     * 去 {@code [标签]}、分段竖线转逗号、中英文感叹号/问号叠加、语气词加波浪号。
     */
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
