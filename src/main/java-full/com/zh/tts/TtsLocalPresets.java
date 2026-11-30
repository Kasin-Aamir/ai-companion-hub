package com.zh.tts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 本地参考音频预设池（情绪 → 参考音频映射，2026-11-06）。
 * <p>
 * bot-config.json 的 {@code ttsLocalPresets} 是字符串化 JSON 数组，每项：
 * <pre>{@code
 * {"name":"原撒娇","voice":"<LOCAL_PATH>-v5\\ref_audio\\ref_8s.wav",
 *  "prompt":"今天天气不错……","emotions":"happy,veryhappy"}
 * }</pre>
 * {@code emotions} 是可选的逗号分隔情绪标签列表（大小写不敏感）；带 emotions 的预设
 * 会被 {@link #pick(List, String)} 按情绪命中，没命中的情绪回落 {@code ttsLocalVoice} 默认参考音频——
 * 这样生气参考音频这类还没录好的情绪可以先留空映射，录好后往配置里补一条即可，无需改代码。
 * <p>
 * 纯函数（铁律⑤）：无 IO、无 Spring，配单测 {@code TtsLocalPresetsTest}。
 * 解析失败（空串/坏 JSON/非数组）一律返回空列表，绝不让配置问题炸掉合成链路（降级死命令）。
 */
public final class TtsLocalPresets {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TtsLocalPresets() {
    }

    /**
     * 一条参考音频预设。
     *
     * @param name     预设名（后台展示用，可空）
     * @param voice    参考音频绝对路径（ref_audio_path），必填；非法项解析时即被丢弃
     * @param prompt   参考音频里说的原话（prompt_text），可空（空则回落引擎默认台词）
     * @param emotions 触发该预设的情绪标签（全小写），空列表 = 不参与情绪匹配
     */
    public record RefPreset(String name, String voice, String prompt, List<String> emotions) {
    }

    /**
     * 解析 ttsLocalPresets 原始字符串。
     * <p>
     * 防御式：null/空白/坏 JSON/非数组/缺 voice 的项 → 全部静默忽略，返回已解析出的合法项
     * （整体坏则返回空列表）。绝不抛异常。
     */
    public static List<RefPreset> parse(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            JsonNode root = MAPPER.readTree(json);
            if (!root.isArray()) {
                return List.of();
            }
            List<RefPreset> presets = new ArrayList<>();
            for (JsonNode node : root) {
                if (node == null || !node.isObject()) {
                    continue;
                }
                String voice = textOf(node, "voice");
                if (voice == null) {
                    continue;
                }
                String emotionsRaw = textOf(node, "emotions");
                List<String> emotions = emotionsRaw == null
                        ? List.of()
                        : Arrays.stream(emotionsRaw.split("[,，;；\\s]+"))
                                .map(String::trim).filter(s -> !s.isEmpty())
                                .map(s -> s.toLowerCase(Locale.ROOT))
                                .toList();
                presets.add(new RefPreset(
                        textOf(node, "name") == null ? "" : textOf(node, "name"),
                        voice,
                        textOf(node, "prompt") == null ? "" : textOf(node, "prompt"),
                        emotions));
            }
            return List.copyOf(presets);
        } catch (Exception e) {
            return List.of();
        }
    }

    /**
     * 按情绪挑预设：返回第一个 emotions 命中的预设；没给情绪 / 没配 / 没命中 → null（调用方回落默认）。
     */
    public static RefPreset pick(List<RefPreset> presets, String emotion) {
        if (presets == null || presets.isEmpty() || emotion == null || emotion.isBlank()) {
            return null;
        }
        String tag = emotion.trim().toLowerCase(Locale.ROOT);
        for (RefPreset p : presets) {
            if (p.emotions() != null && p.emotions().contains(tag)) {
                return p;
            }
        }
        return null;
    }

    /** 取对象字段文本（非文本节点按 null 处理，由调用方给默认值） */
    private static String textOf(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isTextual()) {
            return null;
        }
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }
}
