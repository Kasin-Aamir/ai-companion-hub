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
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 云端语音引擎。
 *
 * <p>客户端按超时配置惰性重建，是为了在配置热更后立即生效，
 * 而不必重启进程。
 */
@Slf4j
@Component
public class CloudApiTtsEngine implements TtsEngine {

    private static final MediaType JSON = MediaType.parse("application/json");

    private final TtsProperties tts;
    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();

    private volatile int cachedTimeoutMs = -1;
    private volatile OkHttpClient cachedClient;

    private OkHttpClient client() {
        int timeout = tts.getTimeoutMs();
        OkHttpClient c = cachedClient;
        if (c == null || cachedTimeoutMs != timeout) {
            c = TtsHttpSupport.newClient(timeout);
            cachedTimeoutMs = timeout;
            cachedClient = c;
        }
        return c;
    }

    public CloudApiTtsEngine(TtsProperties tts, QQBotProperties bot) {
        this.tts = tts;
        this.bot = bot;
    }

    @Override
    public String synthesize(TtsRequest request) {
        try {
            String apiUrl = tts.getApiUrl();

            if (apiUrl == null || apiUrl.isBlank() || !apiUrl.startsWith("http")) {
                return null;
            }
            if (!tts.hasCloudKey()) {
                return null;
            }
            if (request == null || request.text() == null || request.text().isBlank()) {
                return null;
            }

            String voice = request.voice() != null ? request.voice() : tts.getVoice();

            Map<String, Object> body = new HashMap<>();
            body.put("model", tts.getModel() == null || tts.getModel().isBlank() ? "edge-tts" : tts.getModel());
            body.put("voice", voice);
            body.put("text", request.text());
            body.put("format", "mp3");

            body.put("pitch", clampRate(request.pitchOrDefault()));
            body.put("speed", clampRate(request.speedOrDefault()));

            log.info("[cloud] 合成请求 voice={} speed={} pitch={} len={}",
                    voice, request.speedOrDefault(), request.pitchOrDefault(), request.text().length());

            OkHttpClient client = client();
            Request httpRequest = new Request.Builder()
                    .url(apiUrl)
                    .addHeader("X-API-Key", tts.getApiKey())
                    .addHeader("Content-Type", "application/json")
                    .addHeader("Accept", "application/json")
                    .post(RequestBody.create(mapper.writeValueAsString(body), JSON))
                    .build();

            try (Response response = client.newCall(httpRequest).execute()) {
                if (!response.isSuccessful()) {
                    log.warn("[cloud] 合成失败 HTTP {}（降级纯文本）", response.code());
                    return null;
                }
                return TtsHttpSupport.saveFromResponse(response, client, bot.getAudioDir(), tts.getMaxBytes());
            }
        } catch (Exception e) {
            log.warn("[cloud] 合成异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    private static double clampRate(double rate) {
        if (Double.isNaN(rate) || Double.isInfinite(rate)) {
            return 1.0;
        }
        return Math.max(TtsParam.MIN_RATE, Math.min(TtsParam.MAX_RATE, rate));
    }
}
