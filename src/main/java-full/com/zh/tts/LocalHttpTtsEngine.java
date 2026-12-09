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
 * 本地 HTTP TTS 引擎（P5，PLAN §5.2）——对接 <b>GPT-SoVITS v2 API</b>
 * <p>
 * 端点：{@code POST {ttsLocalUrl}/tts}（配置里只填到端口也行，{@link #resolveEndpoint(String)} 自动补 {@code /tts}）。
 * <p>
 * <b>必传参数</b>（缺任何一个，GPT-SoVITS 都会报 400/500 或合成出乱七八糟的音色）：
 * <ul>
 *   <li>{@code text} —— 待合成文本；</li>
 *   <li>{@code ref_audio_path} —— 参考音频<b>绝对路径</b>，取 {@code ttsLocalVoice}；</li>
 *   <li>{@code prompt_text} —— 参考音频里说的原话；</li>
 *   <li>{@code text_lang} / {@code prompt_lang} —— 本机统一 {@code zh}。</li>
 * </ul>
 * <p>
 * 响应：v2 直接回二进制音频（本引擎请求 {@code media_type=wav}，2026-11-03 起，此前 ogg 桌宠端播不出），
 * 落盘扩展名由 {@link TtsHttpSupport#detectExtension} 按魔数决定，
 * 因此产出的文件可以被 {@code MessageHandler#sendVoice} 直接 base64 成 {@code [CQ:record]} 发出。
 * <p>
 * <b>参数与网页端完全对齐</b>（2026-11-02，网页实测声音完美）：{@code text_split_method=cut1}
 * （「凑四句一切」）+ {@code temperature=1.0} + {@code top_k=15} + {@code top_p=1.0} +
 * {@code speed_factor=1.0} + {@code fragment_interval=0.3}。这些值就是 GPT-SoVITS v2 API
 * 与网页端面板的默认值，别再自行改成 0.6/10/0.8 之类的"优化值"。
 * <p>
 * 超时：读超时 20s（本地要现跑声学模型，实测短句已约 12s），连接超时 10s；配置里更大的
 * {@code ttsTimeoutMs} 会覆盖读超时下限。
 * <p>
 * 执行线程：调用方必须跑在 {@code mediaExecutor}（PLAN §0.2），本类自身不新建线程；
 * 任何失败只记 warn 并返回 null，由调用方降级发纯文本，绝不抛异常。
 */
@Slf4j
@Component
public class LocalHttpTtsEngine implements TtsEngine {

    private static final MediaType JSON = MediaType.parse("application/json");

    /** GPT-SoVITS v2 的合成端点；配置只写到端口时由 resolveEndpoint 补上 */
    static final String TTS_PATH = "/tts";

    /** 合成文本语言：本项目对话统一中文 */
    static final String TEXT_LANG = "zh";

    /** 参考音频里说的语言 */
    static final String PROMPT_LANG = "zh";

    /**
     * 参考音频里说的原话（和 ttsLocalVoice 指向的那段切片绑死）。
     * <p>
     * 2026-11-02 起与网页端实测参数对齐：参考音频 {@code X:\GPT-SoVITS-v5\ref_audio\ref_8s.wav}
     * 对应的台词就是下面这句。想不改代码就换台词，用后台「本地参考文本」({@code ttsLocalPrompt})
     * 或 {@code tts.local-prompt-text} 覆盖即可。
     */
    static final String DEFAULT_PROMPT_TEXT =
            "今天天气不错，出门记得带伞。";

    /**
     * 文本切分方式。GPT-SoVITS 的「凑四句一切」在本机源码里对应 {@code cut1}
     * （{@code GPT_SoVITS/inference_webui_fast.py} 的 {@code cut_method} 映射：
     * cut1=凑四句一切，cut4=按英文句号切，cut5=按标点符号切）。
     * 注意别写成 cut4：中文回复里没有英文句号，等于不切分，长句更容易被吞。
     */
    static final String TEXT_SPLIT_METHOD = "cut1";

    /**
     * 采样温度：与网页端面板一致（1.0）。
     * <p>
     * 这是 GPT-SoVITS v2 的默认值，网页端实测声音完美。之前为排查吞字临时压到 0.6，
     * 现在已确认网页端参数链路正确，全部回归网页默认。
     */
    static final double TEMPERATURE = 1.0;

    /** 采样 top_k：与网页端面板一致（15） */
    static final int TOP_K = 15;

    /** 采样 top_p：与网页端面板一致（1.0） */
    static final double TOP_P = 1.0;

    /** 句间停顿秒数：与网页端面板一致（0.3s），对应 v2 API 的 fragment_interval */
    static final double FRAGMENT_INTERVAL = 0.3;

    /** 本地推理读超时：20 秒（需求硬指标） */
    static final int READ_TIMEOUT_MS = 20_000;

    /** 本机连接超时：10 秒 */
    static final int CONNECT_TIMEOUT_MS = 10_000;

    /**
     * 请求的音频容器。2026-11-03 由 ogg 改回 wav：ogg 虽只有 1/15 体积，
     * 但 Windows Media Foundation 默认不解 ogg/vorbis，桌宠 QMediaPlayer 播不出声音；
     * wav 全平台通吃（QQ 语音 base64 后 100KB 量级 / 通话几百 KB，均在可接受范围）。
     */
    static final String MEDIA_TYPE = "wav";

    private final TtsProperties tts;
    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();

    /** 客户端缓存（2026-11-05 加固）：readTimeout 热更变化时才重建 */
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
                // 情绪命中预设池（2026-11-06）：换参考音频 + 换台词，一预设一个音色情绪
                refAudio = preset.voice().trim();
                prompt = (preset.prompt() == null || preset.prompt().isBlank())
                        ? promptText() : preset.prompt().trim();
                log.info("🎙️ [local] 情绪「{}」命中参考音频预设「{}」ref={}",
                        request.emotion(), preset.name(), refAudio);
            } else {
                refAudio = resolveRefAudio(request.voice());
                prompt = promptText();
            }
            if (refAudio == null) {
                // 没有参考音频就没法合成：直接降级纯文本，别去打一个注定 400 的请求
                log.warn("🎙️ [local] 未配置参考音频 ttsLocalVoice，跳过合成（降级纯文本）");
                return null;
            }
            if (!new java.io.File(refAudio).exists()) {
                // 只警告不拦截：bot 与 GPT-SoVITS 异机部署时本侧看不到该路径属正常，让引擎侧给最终裁决
                log.warn("🎙️ [local] 参考音频在本机不存在: {}（路径写错？异机部署可忽略）", refAudio);
            }

            Map<String, Object> body = buildBody(request, refAudio, prompt);
            int readTimeout = Math.max(READ_TIMEOUT_MS, tts.getTimeoutMs());
            // 客户端缓存（2026-11-05 加固）：只在 readTimeout 变化时重建，不每次合成新建连接池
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

            log.info("🎙️ [local] 合成请求 endpoint={} ref={} prompt=\"{}\" split={} temp={} top_k={} top_p={} speed={} pause={} media={} readTimeout={}ms len={}",
                    endpoint, refAudio, body.get("prompt_text"), TEXT_SPLIT_METHOD, TEMPERATURE,
                    TOP_K, TOP_P, body.get("speed_factor"), FRAGMENT_INTERVAL, MEDIA_TYPE,
                    readTimeout, request.text().length());

            long startNs = System.nanoTime();
            try (Response response = client.newCall(httpRequest).execute()) {
                if (!response.isSuccessful()) {
                    log.warn("🎙️ [local] 合成失败 HTTP {}，响应: {}（降级纯文本）",
                            response.code(), errorSnippet(response));
                    return null;
                }
                String path = TtsHttpSupport.saveFromResponse(response, client, bot.getAudioDir(), tts.getMaxBytes());
                if (path != null) {
                    log.info("🎙️ [local] 合成完成 {}ms → {}", (System.nanoTime() - startNs) / 1_000_000, path);
                }
                return path;
            }
        } catch (Exception e) {
            // 超时（SocketTimeoutException）、连接被拒、JSON 解析失败……一律吞掉降级纯文本
            log.warn("🎙️ [local] 合成异常（降级纯文本）: {}", e.toString());
            return null;
        }
    }

    /**
     * 组装 GPT-SoVITS v2 的请求体。
     * <p>
     * 只放 v2 认识的字段（多余字段虽被 pydantic 忽略，但没必要发）；
     * {@code emotion/voice} 这类本项目内部字段只参与日志，不进请求体。
     * 参考文本 {@code prompt} 由调用方解析好传入（情绪命中预设池时是预设台词，否则是配置/默认台词）。
     */
    Map<String, Object> buildBody(TtsRequest request, String refAudioPath, String prompt) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("text", request.text());
        body.put("text_lang", TEXT_LANG);
        body.put("ref_audio_path", refAudioPath);
        body.put("prompt_text", prompt);
        body.put("prompt_lang", PROMPT_LANG);
        body.put("media_type", MEDIA_TYPE);
        body.put("text_split_method", TEXT_SPLIT_METHOD);
        // 语速 / 句间停顿：与网页端面板一致（1.0 / 0.3s）
        body.put("speed_factor", clampRate(request.speedOrDefault()));
        body.put("fragment_interval", FRAGMENT_INTERVAL);
        // 采样三项：与网页端面板一致（temperature=1.0 / top_k=15 / top_p=1.0）
        body.put("temperature", TEMPERATURE);
        body.put("top_k", TOP_K);
        body.put("top_p", TOP_P);
        body.put("streaming_mode", false);
        return body;
    }

    /** 参考音频里说的原话：优先配置项，未配置用项目内置台词 */
    String promptText() {
        String configured = tts.getLocalPromptText();
        return (configured == null || configured.isBlank()) ? DEFAULT_PROMPT_TEXT : configured.trim();
    }

    /**
     * 参考音频绝对路径：{@code ttsLocalVoice}（后台配置的本地路径）是<b>最高优先级</b>。
     * <p>
     * 只有配置不是音频路径（为空/误填云端音色名）时，才退回 {@code request.voice()} 里
     * "看起来像音频文件路径"的值；两者都不是路径 → null，调用方降级纯文本，不去打注定 400 的请求。
     */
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

    /**
     * 把配置的本地地址补成 v2 的 {@code /tts} 端点。
     * <p>
     * 兼容三种写法：{@code http://127.0.0.1:9880}、{@code http://127.0.0.1:9880/}、
     * 已经写全的 {@code http://127.0.0.1:9880/tts}。非法地址返回 null（不发起请求）。
     */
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

    /** 非 2xx 时抓一小段响应体，方便定位 ref_audio_path 不存在之类的配置错误 */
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
