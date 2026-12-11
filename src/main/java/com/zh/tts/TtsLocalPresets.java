package com.zh.tts;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 本地引擎的音色预设。
 *
 * <p>预设名与模型文件路径解耦，是为了让用户只记「音色名」，
 * 换模型时不用改调用方。
 */
public final class TtsLocalPresets {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private TtsLocalPresets() {
    }

    public record RefPreset(String name, String voice, String prompt, List<String> emotions) {
    }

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

    private static String textOf(JsonNode node, String field) {
        JsonNode v = node.get(field);
        if (v == null || !v.isTextual()) {
            return null;
        }
        String s = v.asText().trim();
        return s.isEmpty() ? null : s;
    }
}
