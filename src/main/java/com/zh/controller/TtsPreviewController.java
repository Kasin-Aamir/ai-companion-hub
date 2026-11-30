package com.zh.controller;

import com.zh.config.TtsProperties;
import com.zh.tts.TtsService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 后台语音试听接口。
 *
 * <p>限制文本长度并设默认示例句，是为了防止试听请求传入超长文本
 * 导致合成耗时过长或占用大量内存。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class TtsPreviewController {

    private static final int MAX_TEXT_LEN = 200;

    private static final String DEFAULT_TEXT = "哼，才不是特意等你的呢。不过……你来了的话，也不是不可以陪我聊聊天啦。";

    private final TtsService ttsService;
    private final TtsProperties ttsProperties;

    public TtsPreviewController(TtsService ttsService, TtsProperties ttsProperties) {
        this.ttsService = ttsService;
        this.ttsProperties = ttsProperties;
    }

    @PostMapping("/tts/preview")
    public ResponseEntity<?> preview(@RequestParam("text") String text,
                                     @RequestParam(value = "emotion", required = false) String emotion) {
        String content = sanitize(text);
        String emo = emotion == null || emotion.isBlank() ? null : emotion.trim();

        String path = ttsService.synthesize(content, null, emo);
        if (path == null) {
            return ResponseEntity.status(502)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("success", false, "msg",
                            "合成失败：确认 TTS 引擎地址/参考音频配置有效，且引擎已启动（详见 bot 日志 🎙️ 前缀）"));
        }
        byte[] audio;
        try {
            audio = Files.readAllBytes(Path.of(path));
        } catch (Exception e) {
            log.warn("试听音频读取失败: {}", path);
            return ResponseEntity.status(502)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("success", false, "msg", "合成文件读取失败"));
        } finally {
            try {
                Files.deleteIfExists(Path.of(path));
            } catch (Exception ignored) {
            }
        }
        MediaType type = contentTypeOf(path);
        log.info("后台试听完成: {} 字情绪={} → {} ({} bytes)", content.length(), emo, path, audio.length);
        return ResponseEntity.ok().contentType(type).body(audio);
    }

    static String sanitize(String text) {
        String content = text == null || text.isBlank() ? DEFAULT_TEXT : text.trim();
        return content.length() > MAX_TEXT_LEN ? content.substring(0, MAX_TEXT_LEN) : content;
    }

    static MediaType contentTypeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".wav")) return MediaType.parseMediaType("audio/wav");
        if (p.endsWith(".mp3")) return MediaType.parseMediaType("audio/mpeg");
        if (p.endsWith(".ogg")) return MediaType.parseMediaType("audio/ogg");
        if (p.endsWith(".flac")) return MediaType.parseMediaType("audio/flac");
        if (p.endsWith(".amr")) return MediaType.parseMediaType("audio/amr");
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    static final List<String> KNOWN_EMOTIONS =
            List.of("happy", "veryhappy", "angry", "sad", "shy", "confused", "daily");

    @GetMapping("/tts/presets/check")
    public Map<String, Object> checkPresets() {
        Map<String, Object> resp = new HashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        java.util.Set<String> mapped = new java.util.HashSet<>();

        boolean remote = ttsProperties.getLocalUrl() != null && !ttsProperties.getLocalUrl().isBlank();
        for (com.zh.tts.TtsLocalPresets.RefPreset p : com.zh.tts.TtsLocalPresets.parse(ttsProperties.getLocalPresets())) {
            Map<String, Object> item = new HashMap<>();
            item.put("name", p.name());
            item.put("voice", p.voice());
            item.put("exists", remote ? null : new java.io.File(p.voice()).exists());
            item.put("remote", remote);
            item.put("promptBlank", p.prompt() == null || p.prompt().isBlank());
            item.put("emotions", p.emotions());
            mapped.addAll(p.emotions());
            items.add(item);
        }
        List<String> unmapped = KNOWN_EMOTIONS.stream()
                .filter(e -> !mapped.contains(e))
                .toList();
        resp.put("success", true);
        resp.put("items", items);
        resp.put("unmappedEmotions", unmapped);
        String defaultVoice = ttsProperties.getLocalVoice();
        resp.put("defaultVoiceExists", remote ? null
                : (defaultVoice != null && !defaultVoice.isBlank() && new java.io.File(defaultVoice).exists()));
        resp.put("remote", remote);
        return resp;
    }
}
