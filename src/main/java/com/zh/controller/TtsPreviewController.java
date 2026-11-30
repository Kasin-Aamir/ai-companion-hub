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
 * TTS 试听接口（WebUI 语音页，2026-11-06）。
 * <p>
 * 后台调参考音频/情绪映射后，点「试听」即合成一小段返回音频字节，不用真发一条 QQ 消息。
 * 情绪命中 ttsLocalPresets 预设池时自动换用预设参考音频——正好用来试每条映射的实际效果。
 * <p>
 * <b>线程约定（与 PLAN §0.2 刻意不同）</b>：不跑 mediaExecutor。那是与生图共用的单线程池，
 * 排队可能等上一次分钟级生图；试听是后台低频操作，直接在请求线程同步合成
 * （引擎内部自带 10s 连接 + 20s 读超时，最坏 ~30s 由前端 loading 提示兜住）。
 * <p>
 * 降级死命令：合成失败 / 文本非法 → 502 + JSON msg，绝不抛栈给前台；试听音频读字节后即删，
 * 不在 audio 目录留垃圾。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class TtsPreviewController {

    /** 试听文本上限：够念一句人设台词即可 */
    private static final int MAX_TEXT_LEN = 200;

    /** 默认试听台词：人设味十足，同时覆盖问句语气 */
    private static final String DEFAULT_TEXT = "哼，才不是特意等你的呢。不过……你来了的话，也不是不可以陪我聊聊天啦。";

    private final TtsService ttsService;
    private final TtsProperties ttsProperties;

    public TtsPreviewController(TtsService ttsService, TtsProperties ttsProperties) {
        this.ttsService = ttsService;
        this.ttsProperties = ttsProperties;
    }

    /**
     * 合成试听音频。
     *
     * @param text    试听文本，空则用默认台词；超长截断
     * @param emotion 情绪标签（可空）：local 模式下命中预设池换参考音频；preset 模式下驱动参数映射
     */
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
            log.warn("🔊 试听音频读取失败: {}", path);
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
        log.info("🔊 后台试听完成: {} 字情绪={} → {} ({} bytes)", content.length(), emo, path, audio.length);
        return ResponseEntity.ok().contentType(type).body(audio);
    }

    /** 试听文本清洗：空/空白 → 默认台词；超长截断（纯函数，配单测） */
    static String sanitize(String text) {
        String content = text == null || text.isBlank() ? DEFAULT_TEXT : text.trim();
        return content.length() > MAX_TEXT_LEN ? content.substring(0, MAX_TEXT_LEN) : content;
    }

    /** 按落盘扩展名给 Content-Type（与 TtsHttpSupport.detectExtension 的魔数结果对应） */
    static MediaType contentTypeOf(String path) {
        String p = path.toLowerCase();
        if (p.endsWith(".wav")) return MediaType.parseMediaType("audio/wav");
        if (p.endsWith(".mp3")) return MediaType.parseMediaType("audio/mpeg");
        if (p.endsWith(".ogg")) return MediaType.parseMediaType("audio/ogg");
        if (p.endsWith(".flac")) return MediaType.parseMediaType("audio/flac");
        if (p.endsWith(".amr")) return MediaType.parseMediaType("audio/amr");
        return MediaType.APPLICATION_OCTET_STREAM;
    }

    /** TtsRequest javadoc 约定的全部情绪标签（PresetMapping 六档 + veryhappy） */
    static final List<String> KNOWN_EMOTIONS =
            List.of("happy", "veryhappy", "angry", "sad", "shy", "confused", "daily");

    /**
     * 预设池体检（2026-11-06）：解析 ttsLocalPresets + 检查参考音频文件是否存在 +
     * 找出没被任何预设覆盖的情绪标签。加新参考音频前先跑一遍，路径写错/漏映射当场暴露。
     * 文件存在性只对本机有意义（异机部署一律显示不存在，可忽略）。
     */
    @GetMapping("/tts/presets/check")
    public Map<String, Object> checkPresets() {
        Map<String, Object> resp = new HashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        java.util.Set<String> mapped = new java.util.HashSet<>();
        // 本机 TTS 通过 frp 挂到服务器：参考音频路径由本机服务解析，服务器侧无法判断文件存在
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
