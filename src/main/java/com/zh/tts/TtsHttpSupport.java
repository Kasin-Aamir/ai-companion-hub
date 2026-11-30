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
 * TTS 引擎公用 HTTP 支撑（P5）
 * <p>
 * 收敛 {@code CloudApiTtsEngine} 与 {@code LocalHttpTtsEngine} 的重复逻辑：
 * 统一超时、体积上限、两种响应形态（二进制音频 / 含 audio_url 的 JSON）、落盘。
 * <p>
 * 落盘时<b>按真实音频格式决定扩展名</b>（RIFF/wav、OggS/ogg、ID3/mp3、AMR、SILK…），
 * 不再一律写 {@code .mp3}：GPT-SoVITS v2 默认回 {@code audio/wav}，若硬套 mp3 后缀，
 * 后续转 {@code [CQ:record]} 时容易被按错误的容器解析。
 * <p>
 * <b>铁律</b>：本类所有方法失败只记 warn 并返回 null / false，绝不向上抛异常。
 */
@Slf4j
final class TtsHttpSupport {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 落盘文件名序号：mediaExecutor 并发合成时，同毫秒内也不会互相覆盖 */
    private static final AtomicLong SEQ = new AtomicLong();

    /** 未配置体积上限时的兜底（PLAN §0.2 约定 5MB） */
    private static final long DEFAULT_MAX_BYTES = 5L * 1024 * 1024;

    private TtsHttpSupport() {
    }

    /** 按超时构建共用客户端：连接/读取/写入统一取 timeoutMs（PLAN §0.2 TTS 特例 15s） */
    static OkHttpClient newClient(int timeoutMs) {
        return newClient(timeoutMs, timeoutMs);
    }

    /**
     * 连接与读取分开设超时。
     * <p>
     * 本地 GPT-SoVITS 推理是同步返回整段音频，读超时必须比连接超时宽得多，否则长句必被掐断。
     */
    static OkHttpClient newClient(int connectTimeoutMs, int readTimeoutMs) {
        int c = Math.max(1000, connectTimeoutMs);
        int r = Math.max(1000, readTimeoutMs);
        return new OkHttpClient.Builder()
                .connectTimeout(c, TimeUnit.MILLISECONDS)
                .readTimeout(r, TimeUnit.MILLISECONDS)
                .writeTimeout(c, TimeUnit.MILLISECONDS)
                .build();
    }

    /**
     * 处理一次合成响应：能识别出音频就直接落盘；否则按 JSON（含 audio_url）再下载一层。
     *
     * @param response 已成功的响应
     * @param client   用于下载音频的客户端（复用同一超时）
     * @param audioDir 落盘目录
     * @param maxBytes 体积上限
     * @return 本地文件绝对路径（正斜杠）；失败 null
     */
    static String saveFromResponse(Response response, OkHttpClient client, String audioDir, long maxBytes) {
        try {
            ResponseBody body = response.body();
            if (body == null) {
                log.warn("🎙️ TTS 响应体为空");
                return null;
            }

            long cap = cap(maxBytes);
            long declared = body.contentLength();
            if (declared > cap) {
                log.warn("🎙️ TTS 响应声明体积 {} B > {} B，放弃", declared, cap);
                return null;
            }

            byte[] bytes = body.bytes();
            if (bytes.length == 0) {
                log.warn("🎙️ TTS 返回空内容");
                return null;
            }

            String contentType = body.contentType() == null ? "" : body.contentType().toString().toLowerCase();

            // ① 先按魔数认音频（部分服务 content-type 不准，不能只信 header）
            String ext = detectExtension(bytes, contentType);
            if (ext != null) {
                return writeAudio(bytes, audioDir, cap, ext);
            }

            // ② 不是音频：当 JSON 处理，找 audio_url 再下一层
            String text = new String(bytes, StandardCharsets.UTF_8);
            String audioUrl = extractAudioUrl(text);
            if (audioUrl != null) {
                return downloadToFile(client, audioUrl, audioDir, cap);
            }
            log.warn("🎙️ TTS 返回既非音频也非可识别的 audio_url，响应片段: {}", abbreviate(text));
            return null;
        } catch (Exception e) {
            log.warn("🎙️ TTS 响应处理失败（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    /**
     * 按字节魔数（其次 content-type）判定音频格式，返回不带点的扩展名；判定不出返回 null。
     */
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
        // QQ 原生 silk：0x02 0x23 0x21 0x53 0x49 0x4C 0x4B（0x02 "#!SILK"）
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

    /** 只在 {@code audio/*} 才给结论，避免把 JSON/text 响应误判成音频 */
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

    /** 从 JSON 中挖出 audio_url（兼容 data.audio_url / audio_url / data.url 三种形态） */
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

    /** 下载远端音频并落盘 */
    static String downloadToFile(OkHttpClient client, String url, String audioDir, long maxBytes) {
        try {
            if (url == null || url.isBlank()) {
                return null;
            }
            Request request = new Request.Builder().url(url).build();
            try (Response response = client.newCall(request).execute()) {
                if (!response.isSuccessful() || response.body() == null) {
                    log.warn("🎙️ 音频下载失败 HTTP {}", response.code());
                    return null;
                }
                byte[] bytes = response.body().bytes();
                String ct = response.body().contentType() == null ? "" : response.body().contentType().toString();
                return writeAudio(bytes, audioDir, maxBytes, detectExtension(bytes, ct));
            }
        } catch (Exception e) {
            log.warn("🎙️ 音频下载异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    /** 写音频到磁盘（扩展名按需推断）；空内容 / 超限直接放弃 */
    static String writeAudio(byte[] bytes, String audioDir, long maxBytes) {
        return writeAudio(bytes, audioDir, maxBytes, "mp3");
    }

    /**
     * 写音频到磁盘。
     *
     * @param ext 不带点的扩展名；null/空 时按 mp3 处理
     */
    static String writeAudio(byte[] bytes, String audioDir, long maxBytes, String ext) {
        try {
            if (bytes == null || bytes.length == 0) {
                log.warn("🎙️ TTS 返回空音频");
                return null;
            }
            long cap = cap(maxBytes);
            if (bytes.length > cap) {
                log.warn("🎙️ TTS 音频超限 {} B > {} B，放弃", bytes.length, cap);
                return null;
            }
            File dir = new File(audioDir == null || audioDir.isBlank() ? "./data/audio" : audioDir);
            if (!dir.exists() && !dir.mkdirs()) {
                log.warn("🎙️ 无法创建音频目录 {}", dir.getAbsolutePath());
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
            log.warn("🎙️ 音频落盘失败（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    /** 体积上限：非法值（<=0）回落默认 5MB，避免配置写 0 就把所有语音废掉 */
    private static long cap(long maxBytes) {
        return maxBytes > 0 ? maxBytes : DEFAULT_MAX_BYTES;
    }

    private static String abbreviate(String s) {
        if (s == null) {
            return "";
        }
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
