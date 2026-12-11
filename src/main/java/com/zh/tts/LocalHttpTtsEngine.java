package com.zh.tts;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.config.QQBotProperties;
import com.zh.config.TtsProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 本地 HTTP 语音引擎。
 *
 * <p>超时与文本切分参数集中在常量里，是因为这些值直接决定合成质量与延迟，
 * 调整时需要一处可查的基线。
 */
@Slf4j
@Component
public class LocalHttpTtsEngine implements TtsEngine {

    private static final MediaType JSON = MediaType.parse("application/json");

    static final String TTS_PATH = "/tts";

    static final String TEXT_LANG = "zh";

    static final String PROMPT_LANG = "zh";

    static final String DEFAULT_PROMPT_TEXT =
            "今天天气不错，出门记得带伞。";

    static final String TEXT_SPLIT_METHOD = "cut1";

    static final double TEMPERATURE = 1.0;

    static final int TOP_K = 15;

    static final double TOP_P = 1.0;

    static final double FRAGMENT_INTERVAL = 0.3;

    static final int READ_TIMEOUT_MS = 20_000;

    static final int CONNECT_TIMEOUT_MS = 10_000;

    static final String MEDIA_TYPE = "wav";

    private final TtsProperties tts;
    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile OkHttpClient cachedClient;
    private volatile int cachedReadTimeout = -1;

    public LocalHttpTtsEngine(TtsProperties tts, QQBotProperties bot) {
        this.tts = tts;
        this.bot = bot;
    }

    @Override
    public String synthesize(TtsRequest request) {
        try {
            String endpoint = resolveEndpoint(tts.getLocalUrl());
            if (endpoint == null) {
                return null;
            }
            if (request == null || request.text() == null || request.text().isBlank()) {
                return null;
            }

            String refAudio;
            String prompt;
            TtsLocalPresets.RefPreset preset =
                    TtsLocalPresets.pick(TtsLocalPresets.parse(tts.getLocalPresets()), request.emotion());
            if (preset != null && looksLikeAudioPath(preset.voice())) {

                refAudio = preset.voice().trim();
                prompt = (preset.prompt() == null || preset.prompt().isBlank())
                        ? promptText() : preset.prompt().trim();
                log.info("[local] 情绪「{}」命中参考音频预设「{}」ref={}",
                        request.emotion(), preset.name(), refAudio);
            } else {
                refAudio = resolveRefAudio(request.voice());
                prompt = promptText();
            }
            if (refAudio == null) {

                log.warn("[local] 未配置参考音频 ttsLocalVoice，跳过合成（降级纯文本）");
                return null;
            }
            if (!new java.io.File(refAudio).exists()) {

                log.warn("[local] 参考音频不存在: {}（检查路径配置）", refAudio);
            }

            Map<String, Object> body = buildBody(request, refAudio, prompt);
            int readTimeout = Math.max(READ_TIMEOUT_MS, tts.getTimeoutMs());

            if (cachedClient == null || cachedReadTimeout != readTimeout) {
                cachedClient = TtsHttpSupport.newClient(CONNECT_TIMEOUT_MS, readTimeout);
                cachedReadTimeout = readTimeout;
            }
            OkHttpClient client = cachedClient;

            Request httpRequest = new Request.Builder()
                    .url(endpoint)
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "audio/*, application/json")
                    .post(RequestBody.create(mapper.writeValueAsString(body), JSON))
                    .build();

            log.info("[local] 合成请求 endpoint={} ref={} prompt=\"{}\" split={} temp={} top_k={} top_p={} speed={} pause={} media={} readTimeout={}ms len={}",
                    endpoint, refAudio, body.get("prompt_text"), TEXT_SPLIT_METHOD, TEMPERATURE,
                    TOP_K, TOP_P, body.get("speed_factor"), FRAGMENT_INTERVAL, MEDIA_TYPE,
                    readTimeout, request.text().length());

            long startNs = System.nanoTime();
            try (Response response = client.newCall(httpRequest).execute()) {
                if (!response.isSuccessful()) {
                    log.warn("[local] 合成失败 HTTP {}，响应: {}（降级纯文本）",
                            response.code(), errorSnippet(response));
                    return null;
                }
                String path = TtsHttpSupport.saveFromResponse(response, client, bot.getAudioDir(), tts.getMaxBytes());
                if (path != null) {
                    log.info("[local] 合成完成 {}ms → {}", (System.nanoTime() - startNs) / 1_000_000, path);
                }
                return path;
            }
        } catch (Exception e) {

            log.warn("[local] 合成异常（降级纯文本）: {}", e.toString());
            return null;
        }
    }

    Map<String, Object> buildBody(TtsRequest request, String refAudioPath, String prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", request.text());
        body.put("text_lang", TEXT_LANG);
        body.put("ref_audio_path", refAudioPath);
        body.put("prompt_text", prompt);
        body.put("prompt_lang", PROMPT_LANG);
        body.put("media_type", MEDIA_TYPE);
        body.put("text_split_method", TEXT_SPLIT_METHOD);

        body.put("speed_factor", clampRate(request.speedOrDefault()));
        body.put("fragment_interval", FRAGMENT_INTERVAL);

        body.put("temperature", TEMPERATURE);
        body.put("top_k", TOP_K);
        body.put("top_p", TOP_P);
        body.put("streaming_mode", false);
        return body;
    }

    String promptText() {
        String configured = tts.getLocalPromptText();
        return (configured == null || configured.isBlank()) ? DEFAULT_PROMPT_TEXT : configured.trim();
    }

    static String resolveRefAudio(String voice, String configured) {
        if (looksLikeAudioPath(configured)) {
            return configured.trim();
        }
        if (looksLikeAudioPath(voice)) {
            return voice.trim();
        }
        return null;
    }

    private String resolveRefAudio(String voice) {
        return resolveRefAudio(voice, tts.getLocalVoice());
    }

    static boolean looksLikeAudioPath(String s) {
        if (s == null || s.isBlank()) {
            return false;
        }
        String v = s.trim().toLowerCase();
        boolean hasSep = v.contains("\\") || v.contains("/");
        boolean audioExt = v.endsWith(".wav") || v.endsWith(".mp3") || v.endsWith(".ogg")
                || v.endsWith(".flac") || v.endsWith(".m4a") || v.endsWith(".amr");
        return hasSep && audioExt;
    }

    static String resolveEndpoint(String baseUrl) {
        if (baseUrl == null || baseUrl.isBlank()) {
            return null;
        }
        String u = baseUrl.trim();
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            return null;
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        if (u.isEmpty()) {
            return null;
        }
        return u.endsWith(TTS_PATH) ? u : u + TTS_PATH;
    }

    private static String errorSnippet(Response response) {
        try {
            ResponseBody body = response.body();
            if (body == null) {
                return "";
            }
            String s = body.string();
            if (s.length() > 200) {
                s = s.substring(0, 200) + "…";
            }
            return s.replaceAll("\\s+", " ");
        } catch (Exception e) {
            return "<无法读取>";
        }
    }

    static double clampRate(double rate) {
        if (Double.isNaN(rate) || Double.isInfinite(rate)) {
            return 1.0;
        }
        return Math.max(TtsParam.MIN_RATE, Math.min(TtsParam.MAX_RATE, rate));
    }

}
