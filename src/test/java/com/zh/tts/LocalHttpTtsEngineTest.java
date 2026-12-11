package com.zh.tts;

import com.zh.config.QQBotProperties;
import com.zh.config.TtsProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * LocalHttpTtsEngine 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class LocalHttpTtsEngineTest {

    private static final String REF_AUDIO = "X:\\models\\ref_audio\\ref_8s.wav";

    private static final String PROMPT_TEXT = "今天天气不错，出门记得带伞。";

    private LocalHttpTtsEngine engine(TtsProperties props) {
        QQBotProperties bot = new QQBotProperties();
        return new LocalHttpTtsEngine(props, bot);
    }

    private TtsProperties localProps(String url, String voice) {
        TtsProperties props = new TtsProperties();
        props.setMode("local");
        props.setLocalUrl(url);
        props.setLocalVoice(voice);
        return props;
    }

    @Test
    @DisplayName("端点拼接：只填端口 / 带斜杠 / 已写全 /tts 都落到 POST /tts")
    void resolveEndpoint_variants() {
        assertEquals("http://127.0.0.1:9880/tts", LocalHttpTtsEngine.resolveEndpoint("http://127.0.0.1:9880"));
        assertEquals("http://127.0.0.1:9880/tts", LocalHttpTtsEngine.resolveEndpoint("http://127.0.0.1:9880/"));
        assertEquals("http://127.0.0.1:9880/tts", LocalHttpTtsEngine.resolveEndpoint("  http://127.0.0.1:9880//  "));
        assertEquals("http://127.0.0.1:9880/tts", LocalHttpTtsEngine.resolveEndpoint("http://127.0.0.1:9880/tts"));
        assertEquals("https://tts.internal:9000/tts", LocalHttpTtsEngine.resolveEndpoint("https://tts.internal:9000"));
    }

    @Test
    @DisplayName("端点非法：空 / 非 http(s) → null，不发起请求")
    void resolveEndpoint_invalid() {
        assertNull(LocalHttpTtsEngine.resolveEndpoint(null));
        assertNull(LocalHttpTtsEngine.resolveEndpoint("   "));
        assertNull(LocalHttpTtsEngine.resolveEndpoint("127.0.0.1:9880"));
        assertNull(LocalHttpTtsEngine.resolveEndpoint("ftp://127.0.0.1:9880"));
    }

    @Test
    @DisplayName("请求体包含 v2 五个必传字段：text / ref_audio_path / prompt_text / text_lang / prompt_lang")
    void buildBody_requiredFields() {
        LocalHttpTtsEngine engine = engine(localProps("http://127.0.0.1:9880", REF_AUDIO));
        Map<String, Object> body = engine.buildBody(new TtsRequest("你好呀", "happy", null, null, null), REF_AUDIO, PROMPT_TEXT);

        assertEquals("你好呀", body.get("text"));
        assertEquals(REF_AUDIO, body.get("ref_audio_path"));
        assertEquals(PROMPT_TEXT, body.get("prompt_text"));
        assertEquals("zh", body.get("text_lang"));
        assertEquals("zh", body.get("prompt_lang"));

        assertEquals("wav", body.get("media_type"));

        assertEquals("cut1", body.get("text_split_method"));
        assertEquals(1.0, body.get("speed_factor"));
        assertEquals(0.3, body.get("fragment_interval"));
        assertEquals(false, body.get("streaming_mode"));

        assertEquals(1.0, body.get("temperature"));
        assertEquals(15, body.get("top_k"));
        assertEquals(1.0, body.get("top_p"));

        assertFalse(body.containsKey("emotion"));
        assertFalse(body.containsKey("voice"));
        assertFalse(body.containsKey("pitch"));
        assertFalse(body.containsKey("format"));
    }

    @Test
    @DisplayName("请求体字段顺序稳定，且中文经 Jackson 序列化后仍是 UTF-8 原文")
    void buildBody_serializesUtf8() throws Exception {
        LocalHttpTtsEngine engine = engine(localProps("http://127.0.0.1:9880", REF_AUDIO));
        Map<String, Object> body = engine.buildBody(new TtsRequest("哼，才不想你", null, null, null, null), REF_AUDIO, LocalHttpTtsEngine.DEFAULT_PROMPT_TEXT);

        String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(body);
        assertTrue(json.startsWith("{\"text\":\"哼，才不想你\",\"text_lang\":\"zh\",\"ref_audio_path\":"),
                "字段顺序应为 text → text_lang → ref_audio_path，实际: " + json);

        assertTrue(json.contains(LocalHttpTtsEngine.DEFAULT_PROMPT_TEXT));
        assertTrue(json.contains("X:\\\\models"));
    }

    @Test
    @DisplayName("speed_factor 夹在 [0.5, 2.0]，非法值回落 1.0")
    void buildBody_speedClamped() {
        LocalHttpTtsEngine engine = engine(localProps("http://127.0.0.1:9880", REF_AUDIO));
        assertEquals(0.5, engine.buildBody(new TtsRequest("t", null, null, 0.1, null), REF_AUDIO, PROMPT_TEXT).get("speed_factor"));
        assertEquals(2.0, engine.buildBody(new TtsRequest("t", null, null, 9.0, null), REF_AUDIO, PROMPT_TEXT).get("speed_factor"));
        assertEquals(1.0, engine.buildBody(new TtsRequest("t", null, null, Double.NaN, null), REF_AUDIO, PROMPT_TEXT).get("speed_factor"));
    }

    @Test
    @DisplayName("prompt_text 可被 tts.local-prompt-text 覆盖（换参考音频不必改代码）")
    void promptText_configurable() {
        TtsProperties props = localProps("http://127.0.0.1:9880", REF_AUDIO);
        props.setLocalPromptText("  今天天气真不错  ");
        LocalHttpTtsEngine engine = engine(props);

        assertEquals("今天天气真不错", engine.buildBody(new TtsRequest("t", null, null, null, null), REF_AUDIO, engine.promptText())
                .get("prompt_text"));
    }

    @Test
    @DisplayName("ref_audio_path 优先取配置的 ttsLocalVoice；配置为空才退回路径型 voice")
    void resolveRefAudio_prefersConfig() {
        assertEquals(REF_AUDIO, LocalHttpTtsEngine.resolveRefAudio(null, REF_AUDIO));
        assertEquals(REF_AUDIO, LocalHttpTtsEngine.resolveRefAudio("zh-CN-XiaoyiNeural", REF_AUDIO));
        assertEquals(REF_AUDIO, LocalHttpTtsEngine.resolveRefAudio("happy", REF_AUDIO));

        assertEquals(REF_AUDIO, LocalHttpTtsEngine.resolveRefAudio("/data/voice/a.wav", REF_AUDIO));

        assertEquals("/data/voice/a.wav", LocalHttpTtsEngine.resolveRefAudio("/data/voice/a.wav", ""));
        assertEquals("/data/voice/a.wav", LocalHttpTtsEngine.resolveRefAudio("/data/voice/a.wav", "zh-CN-XiaoyiNeural"));
        assertNull(LocalHttpTtsEngine.resolveRefAudio("zh-CN-XiaoyiNeural", ""));
    }

    @Test
    @DisplayName("未配置参考音频 → synthesize 直接 null（不打注定失败的请求）")
    void noRefAudio_returnsNull() {
        LocalHttpTtsEngine engine = engine(localProps("http://127.0.0.1:9880", ""));
        assertDoesNotThrow(() -> assertNull(engine.synthesize(new TtsRequest("你好", null, null, null, null))));
    }

    @Test
    @DisplayName("地址非法 / 文本为空 → null，绝不抛异常")
    void invalidInput_returnsNull() {
        LocalHttpTtsEngine engine = engine(localProps("127.0.0.1:9880", REF_AUDIO));
        assertNull(engine.synthesize(new TtsRequest("你好", null, null, null, null)));

        LocalHttpTtsEngine ok = engine(localProps("http://127.0.0.1:9880", REF_AUDIO));
        assertNull(ok.synthesize(new TtsRequest("   ", null, null, null, null)));
        assertNull(ok.synthesize(null));
    }

    @Test
    @DisplayName("情绪命中预设池：换参考音频 + 换台词；没命中/没配 emotions 回落默认 ttsLocalVoice")
    void synthesize_presetPicked() {
        TtsProperties props = localProps("http://127.0.0.1:9880", REF_AUDIO);
        props.setLocalPresets("[{\"name\":\"撒娇\",\"voice\":\"X:\\\\GPT-SoVITS\\\\ref_audio\\\\ref_8s.wav\","
                + "\"prompt\":\"今天天气不错\",\"emotions\":\"happy,veryhappy\"}]");
        LocalHttpTtsEngine engine = engine(props);

        TtsLocalPresets.RefPreset picked = TtsLocalPresets.pick(
                TtsLocalPresets.parse(props.getLocalPresets()), "happy");
        assertNotNull(picked);
        assertEquals("X:\\GPT-SoVITS\\ref_audio\\ref_8s.wav", picked.voice());
        assertEquals("今天天气不错", picked.prompt());

        assertNull(TtsLocalPresets.pick(TtsLocalPresets.parse(props.getLocalPresets()), "sad"));
        assertNull(TtsLocalPresets.pick(TtsLocalPresets.parse(props.getLocalPresets()), null));

        TtsLocalPresets.RefPreset bad = new TtsLocalPresets.RefPreset("坏配置", "zh-CN-XiaoyiNeural", "台词",
                List.of("happy"));
        assertFalse(LocalHttpTtsEngine.looksLikeAudioPath(bad.voice()));
    }

    @Test
    @DisplayName("预设台词为空时回落引擎默认/配置台词（prompt 由调用方解析后传入）")
    void presetPrompt_blankFallsBack() {
        LocalHttpTtsEngine engine = engine(localProps("http://127.0.0.1:9880", REF_AUDIO));

        Map<String, Object> body = engine.buildBody(new TtsRequest("t", "happy", null, null, null),
                REF_AUDIO, engine.promptText());
        assertEquals(LocalHttpTtsEngine.DEFAULT_PROMPT_TEXT, body.get("prompt_text"));
    }

    @Test
    @DisplayName("按魔数识别 wav / ogg / mp3 / amr / silk，content-type 只作兜底")
    void detectExtension_magic() {
        assertEquals("wav", TtsHttpSupport.detectExtension(bytes(0x52, 0x49, 0x46, 0x46, 1, 2), ""));
        assertEquals("ogg", TtsHttpSupport.detectExtension(bytes(0x4F, 0x67, 0x67, 0x53, 0, 2), "audio/mpeg"));
        assertEquals("mp3", TtsHttpSupport.detectExtension(bytes(0x49, 0x44, 0x33, 4, 0, 0), ""));
        assertEquals("mp3", TtsHttpSupport.detectExtension(bytes(0xFF, 0xFB, 0x90, 0x64), ""));
        assertEquals("flac", TtsHttpSupport.detectExtension(bytes('f', 'L', 'a', 'C', 0), ""));
        assertEquals("amr", TtsHttpSupport.detectExtension(bytes('#', '!', 'A', 'M', 'R'), ""));
        assertEquals("silk", TtsHttpSupport.detectExtension(bytes(0x02, '#', '!', 'S', 'I', 'L', 'K'), ""));

        assertNull(TtsHttpSupport.detectExtension("{\"detail\":\"bad ref\"}".getBytes(), "application/json"));
        assertNull(TtsHttpSupport.detectExtension(new byte[0], ""));
    }

    @Test
    @DisplayName("content-type 兜底只在 audio/* 生效")
    void extensionFromContentType_onlyAudio() {
        assertEquals("wav", TtsHttpSupport.extensionFromContentType("audio/wav"));
        assertEquals("ogg", TtsHttpSupport.extensionFromContentType("audio/ogg; codecs=opus"));
        assertEquals("mp3", TtsHttpSupport.extensionFromContentType("audio/mpeg"));
        assertNull(TtsHttpSupport.extensionFromContentType("application/json"));
        assertNull(TtsHttpSupport.extensionFromContentType("text/plain"));
        assertNull(TtsHttpSupport.extensionFromContentType(null));
    }

    @Test
    @DisplayName("落盘扩展名跟随真实格式（ogg 响应不会被硬命名成 .mp3）")
    void writeAudio_usesRealExtension(@TempDir Path dir) {
        byte[] ogg = bytes(0x4F, 0x67, 0x67, 0x53, 0, 2, 0, 0, 9, 9, 9);
        String path = TtsHttpSupport.writeAudio(ogg, dir.toString(), 5 * 1024 * 1024,
                TtsHttpSupport.detectExtension(ogg, "audio/ogg"));
        assertNotNull(path);
        assertTrue(path.endsWith(".ogg"), path);
        assertTrue(new File(path).isFile());
        assertTrue(path.contains("/"), "落盘路径统一用正斜杠，便于直接拼 file:///");
    }

    @Test
    @DisplayName("落盘：空音频 / 超限返回 null；maxBytes 配 0 时回落 5MB 而不是全废")
    void writeAudio_guards(@TempDir Path dir) {
        assertNull(TtsHttpSupport.writeAudio(new byte[0], dir.toString(), 1024, "ogg"));
        assertNull(TtsHttpSupport.writeAudio(new byte[2048], dir.toString(), 1024, "ogg"));

        byte[] small = bytes(0x4F, 0x67, 0x67, 0x53, 0, 2);
        assertNotNull(TtsHttpSupport.writeAudio(small, dir.toString(), 0, "ogg"));
    }

    @Test
    @DisplayName("并发落盘不互相覆盖（文件名带自增序号）")
    void writeAudio_uniqueNames(@TempDir Path dir) {
        byte[] ogg = bytes(0x4F, 0x67, 0x67, 0x53, 0, 2);
        String a = TtsHttpSupport.writeAudio(ogg, dir.toString(), 1024, "ogg");
        String b = TtsHttpSupport.writeAudio(ogg, dir.toString(), 1024, "ogg");
        assertNotNull(a);
        assertNotNull(b);
        assertNotEquals(a, b);
    }

    private static byte[] bytes(int... values) {
        byte[] out = new byte[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = (byte) values[i];
        }
        return out;
    }
}
