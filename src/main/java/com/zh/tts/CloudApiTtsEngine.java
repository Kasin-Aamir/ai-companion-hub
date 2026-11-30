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
 * 云端 TTS 引擎（P5，PLAN §5.2）
 * <p>
 * 对接聚合 API / 大厂 API（OpenAI 格式或 UnifiedTTS 形态），用用户自己的 {@code apiKey} 与克隆 {@code voiceId}。
 * 迁移自原 {@code AIService.generateVoice}，行为保持向后兼容：
 * <ul>
 *   <li>请求体沿用原 UnifiedTTS 形态（model / voice / text / format / pitch / speed）；</li>
 *   <li>响应两形态都吃：{@code audio/*} 二进制直接落盘，JSON 则取 {@code data.audio_url} 再下载。</li>
 * </ul>
 * 失败一律返回 null（PLAN §5.8），绝不抛异常。
 */
@Slf4j
@Component
public class CloudApiTtsEngine implements TtsEngine {

    private static final MediaType JSON = MediaType.parse("application/json");

    private final TtsProperties tts;
    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 客户端缓存（2026-11-05 加固）：只在 timeoutMs 热更变化时重建，不再每次合成新建连接池+线程 */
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
            // 🚨 防呆（沿用原逻辑）：Key / URL 缺失或不是 http(s)，直接返回 null 让调用方发文字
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
            // 引擎侧再夹一次（PLAN §10-10：引擎侧也要夹一次）
            body.put("pitch", clampRate(request.pitchOrDefault()));
            body.put("speed", clampRate(request.speedOrDefault()));

            log.info("🎙️ [cloud] 合成请求 voice={} speed={} pitch={} len={}",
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
                    log.warn("🎙️ [cloud] 合成失败 HTTP {}（降级纯文本）", response.code());
                    return null;
                }
                return TtsHttpSupport.saveFromResponse(response, client, bot.getAudioDir(), tts.getMaxBytes());
            }
        } catch (Exception e) {
            log.warn("🎙️ [cloud] 合成异常（降级纯文本）: {}", e.getMessage());
            return null;
        }
    }

    /** 引擎侧夹取：兜底非法数值（NaN/Infinity 已在 TtsParam 处理，这里防默认值被配歪） */
    private static double clampRate(double rate) {
        if (Double.isNaN(rate) || Double.isInfinite(rate)) {
            return 1.0;
        }
        return Math.max(TtsParam.MIN_RATE, Math.min(TtsParam.MAX_RATE, rate));
    }
}
