package com.zh.tts;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 语音 HTTP 调用的公共支撑。
 *
 * <p>把请求构造与错误处理抽出，是为了让各引擎在鉴权、超时等细节上保持一致，
 * 避免同一类问题在不同引擎里各修一遍。
 */
@Slf4j
final class TtsHttpSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static final AtomicLong SEQ = new AtomicLong();

    private static final long DEFAULT_MAX_BYTES = 5L * 1024 * 1024;

    private TtsHttpSupport() {
    }

    static OkHttpClient newClient(int timeoutMs) {
        return newClient(timeoutMs, timeoutMs);
    }

    static OkHttpClient newClient(int connectTimeoutMs, int readTimeoutMs) {
        int c = Math.max(1000, connectTimeoutMs);
        int r = Math.max(1000, readTimeoutMs);
        return new OkHttpClient.Builder()
                .connectTimeout(c, TimeUnit.MILLISECONDS)
                .readTimeout(r, TimeUnit.MILLISECONDS)
                .writeTimeout(c, TimeUnit.MILLISECONDS)
                .build();
    }

    static String saveFromResponse(Response response, OkHttpClient client, String audioDir, long maxBytes) {
        try {
            ResponseBody body = response.body();
            if (body == null) {
                log.warn("TTS 响应体为空");
                return null;
            }

            long cap = cap(maxBytes);
            long declared = body.contentLength();
            // 声明体积就能拒的先拒：省掉把几十兆音频读进内存这一步。
            if (declared > cap) {
                log.warn("TTS 响应声明体积 {} B > {} B，放弃", declared, cap);
                return null;
            }

            byte[] bytes = body.bytes();
            if (bytes.length == 0) {
                log.warn("TTS 返回空内容");
                return null;
            }

            String contentType = body.contentType() == null ? "" : body.contentType().toString().toLowerCase();

            String ext = detectExtension(bytes, contentType);
            if (ext != null) {
                return writeAudio(bytes, audioDir, cap, ext);
            }

            String text = new String(bytes, StandardCharsets.UTF_8);
            String audioUrl = extractAudioUrl(text);
            if (audioUrl != null) {
                return downloadToFile(client, audioUrl, audioDir, cap);
            }
            log.warn("TTS 返回既非音频也非可识别的 audio_url，响应片段: {}", abbreviate(text));
            return null;
        } catch (Exception e) {
            log.warn("TTS 响应处理失败（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    static String detectExtension(byte[] b, String contentType) {
        if (b == null || b.length < 4) {
            return null;
        }
        if (b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F') {
            return "wav";
        }
        if (b[0] == 'O' && b[1] == 'g' && b[2] == 'g' && b[3] == 'S') {
            return "ogg";
        }
        if (b[0] == 'I' && b[1] == 'D' && b[2] == '3') {
            return "mp3";
        }
        if (b[0] == 'f' && b[1] == 'L' && b[2] == 'a' && b[3] == 'C') {
            return "flac";
        }
        if (b[0] == '#' && b[1] == '!' && b[2] == 'A' && b[3] == 'M') {
            return "amr";
        }

        if ((b[0] & 0xFF) == 0x02 && b[1] == '#') {
            return "silk";
        }
        int b0 = b[0] & 0xFF;
        int b1 = b[1] & 0xFF;
        if (b0 == 0xFF && (b1 == 0xFB || b1 == 0xF3 || b1 == 0xF2 || b1 == 0xFA)) {
            return "mp3";
        }
        return extensionFromContentType(contentType);
    }

    static String extensionFromContentType(String contentType) {
        if (contentType == null) {
            return null;
        }
        String ct = contentType.toLowerCase();
        int semi = ct.indexOf(';');
        if (semi >= 0) {
            ct = ct.substring(0, semi).trim();
        }
        if (!ct.startsWith("audio/")) {
            return null;
        }
        return switch (ct.substring("audio/".length()).trim()) {
            case "wav", "x-wav", "wave", "vnd.wave" -> "wav";
            case "ogg", "opus", "vorbis" -> "ogg";
            case "mpeg", "mp3" -> "mp3";
            case "amr" -> "amr";
            case "flac", "x-flac" -> "flac";
            case "aac" -> "aac";
            case "silk" -> "silk";
            default -> "mp3";
        };
    }

    @SuppressWarnings("unchecked")
    static String extractAudioUrl(String json) {
        try {
            Map<String, Object> map = MAPPER.readValue(json, Map.class);
            Object data = map.get("data");
            if (data instanceof Map<?, ?> dataMap) {
                String url = firstString((Map<String, Object>) dataMap, "audio_url", "url", "audioUrl");
                if (url != null) {
                    return url;
                }
            }
            return firstString(map, "audio_url", "url", "audioUrl");
        } catch (Exception e) {
            return null;
        }
    }

    private static String firstString(Map<String, Object> map, String... keys) {
        for (String k : keys) {
            Object v = map.get(k);
            if (v instanceof String s && !s.isBlank()) {
                return s;
            }
        }
        return null;
    }

    static String downloadToFile(OkHttpClient client, String url, String audioDir, long maxBytes) {
        try {
            if (url == null || url.isBlank()) {
                return null;
            }
            Request request = new Request.Builder().url(url).build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    log.warn("音频下载失败 HTTP {}", response.code());
                    return null;
                }
                byte[] bytes = response.body().bytes();
                String ct = response.body().contentType() == null ? "" : response.body().contentType().toString();
                return writeAudio(bytes, audioDir, maxBytes, detectExtension(bytes, ct));
            }
        } catch (Exception e) {
            log.warn("音频下载异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    static String writeAudio(byte[] bytes, String audioDir, long maxBytes) {
        return writeAudio(bytes, audioDir, maxBytes, "mp3");
    }

    static String writeAudio(byte[] bytes, String audioDir, long maxBytes, String ext) {
        try {
            if (bytes == null || bytes.length == 0) {
                log.warn("TTS 返回空音频");
                return null;
            }
            long cap = cap(maxBytes);
            if (bytes.length > cap) {
                log.warn("TTS 音频超限 {} B > {} B，放弃", bytes.length, cap);
                return null;
            }
            File dir = new File(audioDir == null || audioDir.isBlank() ? "./data/audio" : audioDir);
            if (!dir.exists() && !dir.mkdirs()) {
                log.warn("无法创建音频目录 {}", dir.getAbsolutePath());
                return null;
            }
            String suffix = (ext == null || ext.isBlank()) ? "mp3" : ext.trim().toLowerCase();
            File audioFile = new File(dir,
                    "voice_" + System.currentTimeMillis() + "_" + SEQ.incrementAndGet() + "." + suffix);
            try (FileOutputStream fos = new FileOutputStream(audioFile)) {
                fos.write(bytes);
            }
            return audioFile.getAbsolutePath().replace("\\", "/");
        } catch (Exception e) {
            log.warn("音频落盘失败（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    private static long cap(long maxBytes) {
        // 配置缺失时给 5MB 上限：TTS 服务异常返回超大文件时直接放弃，别把磁盘写满。
        return maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
