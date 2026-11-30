package com.zh.pet;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * PetEventCodec 纯函数单测：出站事件字段完整性 + 入站命令解析容错。
 */
class PetEventCodecTest {

    private final ObjectMapper mapper = new ObjectMapper();

    private JsonNode parse(String json) throws Exception {
        return mapper.readTree(json);
    }

    @Test
    void messageEventContainsAllFields() throws Exception {
        String json = PetEventCodec.message(123L, "主人", false, "在吗");
        JsonNode n = parse(json);
        assertEquals("message", n.path("type").asText());
        assertEquals(123L, n.path("userId").asLong());
        assertEquals("主人", n.path("nickname").asText());
        assertFalse(n.path("isGroup").asBoolean());
        assertEquals("在吗", n.path("text").asText());
    }

    @Test
    void replyAndProactiveEvents() throws Exception {
        JsonNode r = parse(PetEventCodec.reply(1L, "哼，才不想你"));
        assertEquals("reply", r.path("type").asText());
        assertEquals("哼，才不想你", r.path("text").asText());

        JsonNode p = parse(PetEventCodec.proactive(1L, "该喝水啦"));
        assertEquals("proactive", p.path("type").asText());
        assertEquals("该喝水啦", p.path("text").asText());
    }

    @Test
    void stateEventHasLevelWordButPromptStyle() throws Exception {
        String json = PetEventCodec.state(1L, 5678, "知己", "开心", 42);
        JsonNode n = parse(json);
        assertEquals("state", n.path("type").asText());
        assertEquals(5678, n.path("affection").asInt());
        assertEquals(5, n.path("level").asInt());
        assertEquals("知己", n.path("levelWord").asText());
        assertEquals("开心", n.path("mood").asText());
        assertEquals(42, n.path("daysKnown").asInt());
    }

    @Test
    void stateDaysKnownClampedToAtLeastOne() throws Exception {
        assertEquals(1, parse(PetEventCodec.state(1L, 0, "厌恶", "平静", 0)).path("daysKnown").asInt());
    }

    @Test
    void stateLevelClampedToValidRange() throws Exception {
        assertEquals(0, parse(PetEventCodec.state(1L, -50, "厌恶", "平静", 1)).path("level").asInt());
        assertEquals(10, parse(PetEventCodec.state(1L, 99999, "永恒", "平静", 1)).path("level").asInt());
    }

    @Test
    void textFieldsTruncatedTo300() throws Exception {
        String longText = "啊".repeat(500);
        JsonNode n = parse(PetEventCodec.reply(1L, longText));
        assertEquals(300, n.path("text").asText().length());
    }

    @Test
    void nullAndEmptyTextBecomeEmptyString() throws Exception {
        JsonNode n = parse(PetEventCodec.message(1L, null, true, null));
        assertEquals("", n.path("nickname").asText());
        assertEquals("", n.path("text").asText());
    }

    @Test
    void pongIsFixedJson() {
        assertEquals("{\"type\":\"pong\"}", PetEventCodec.pong());
    }

    // ===== 入站命令 =====

    @Test
    void decodePokeAndPing() {
        assertEquals(PetEventCodec.CommandType.POKE, PetEventCodec.decode("{\"type\":\"poke\"}").type());
        assertEquals(PetEventCodec.CommandType.PING, PetEventCodec.decode("{\"type\":\"ping\"}").type());
        assertEquals(PetEventCodec.CommandType.GET_STATE, PetEventCodec.decode("{\"type\":\"get_state\"}").type());
    }

    // ===== 打电话协议（PLAN §11.6）=====

    @Test
    void decodeCallCommands() {
        assertEquals(PetEventCodec.CommandType.CALL_START, PetEventCodec.decode("{\"type\":\"call_start\"}").type());
        assertEquals(PetEventCodec.CommandType.CALL_END, PetEventCodec.decode("{\"type\":\"call_end\"}").type());

        PetEventCodec.PetCommand cmd = PetEventCodec.decode("{\"type\":\"call_text\",\"text\":\" 喂，是我 \"}");
        assertEquals(PetEventCodec.CommandType.CALL_TEXT, cmd.type());
        assertEquals("喂，是我", cmd.text()); // trim 过
    }

    @Test
    void decodeCallTextWithoutTextIsRejected() {
        assertNull(PetEventCodec.decode("{\"type\":\"call_text\"}"));
        assertNull(PetEventCodec.decode("{\"type\":\"call_text\",\"text\":\"   \"}"));
    }

    @Test
    void pokeCommandHasNullText() {
        assertNull(PetEventCodec.decode("{\"type\":\"poke\"}").text());
    }

    // ===== 屏幕偷看协议（PLAN §11.8）=====

    @Test
    void decodeScreenCommand() {
        String payload = "{\"type\":\"screen\",\"image\":\"" + "a".repeat(1000) + "\",\"force\":true}";
        PetEventCodec.PetCommand cmd = PetEventCodec.decode(payload);
        assertEquals(PetEventCodec.CommandType.SCREEN, cmd.type());
        assertEquals(1000, cmd.image().length());
        assertTrue(cmd.force());

        // 默认 force=false（自动偷看）
        PetEventCodec.PetCommand auto = PetEventCodec.decode(
                "{\"type\":\"screen\",\"image\":\"abc\"}");
        assertFalse(auto.force());
    }

    @Test
    void decodeScreenRejectsMissingOrOversizedImage() {
        assertNull(PetEventCodec.decode("{\"type\":\"screen\"}"));
        // 超 2MB base64 直接拒绝（防大帧打爆 WS）
        String oversized = "{\"type\":\"screen\",\"image\":\"" + "a".repeat(2_000_001) + "\"}";
        assertNull(PetEventCodec.decode(oversized));
    }

    @Test
    void screenWatchEventFields() throws Exception {
        JsonNode n = parse(PetEventCodec.screenWatch(true, 15));
        assertEquals("screen_watch", n.path("type").asText());
        assertTrue(n.path("enabled").asBoolean());
        assertEquals(15, n.path("interval").asInt());

        // 关闭也下发（桌宠据此停表），间隔最小保护 1
        JsonNode off = parse(PetEventCodec.screenWatch(false, 0));
        assertFalse(off.path("enabled").asBoolean());
        assertEquals(1, off.path("interval").asInt());
    }

    // ===== 摸头互动 / 记忆可视化协议（PLAN §11.9）=====

    @Test
    void decodeTouchCommands() {
        assertEquals(PetEventCodec.CommandType.TOUCH, PetEventCodec.decode("{\"type\":\"touch\",\"text\":\"head_pat\"}").type());
        assertEquals(PetEventCodec.CommandType.TOUCH, PetEventCodec.decode("{\"type\":\"touch\",\"text\":\"tickle\"}").type());
        // 白名单外的动作拒绝（防乱传串进 prompt）
        assertNull(PetEventCodec.decode("{\"type\":\"touch\",\"text\":\"hack_the_planet\"}"));
        assertNull(PetEventCodec.decode("{\"type\":\"touch\"}"));
    }

    @Test
    void memoriesEventFormat() throws Exception {
        JsonNode n = parse(PetEventCodec.memories(java.util.List.of("主人喜欢在深夜写代码", "答应周末一起打游戏")));
        assertEquals("memories", n.path("type").asText());
        assertEquals(2, n.path("items").size());
        assertEquals("主人喜欢在深夜写代码", n.path("items").get(0).asText());
        // 空列表也合法（桌宠显示"还什么都没记住"）
        assertEquals(0, parse(PetEventCodec.memories(java.util.List.of())).path("items").size());
    }

    @Test
    void callVoiceCarriesEmotion() throws Exception {
        JsonNode v = parse(PetEventCodec.callVoice("D:\\a\\t.wav", "happy"));
        assertEquals("happy", v.path("emotion").asText());
        assertEquals("", parse(PetEventCodec.callVoice("D:\\a\\t.wav", null)).path("emotion").asText());
    }

    @Test
    void callReplyAndVoiceEvents() throws Exception {
        JsonNode r = parse(PetEventCodec.callReply("喂？听得到吗"));
        assertEquals("call_reply", r.path("type").asText());
        assertEquals("喂？听得到吗", r.path("text").asText());

        JsonNode v = parse(PetEventCodec.callVoice("D:\\data\\audio\\tts_1.ogg", "happy"));
        assertEquals("call_voice", v.path("type").asText());
        assertEquals("D:\\data\\audio\\tts_1.ogg", v.path("path").asText());
    }

    @Test
    void decodeInvalidReturnsNull() {
        assertNull(PetEventCodec.decode(null));
        assertNull(PetEventCodec.decode("   "));
        assertNull(PetEventCodec.decode("not-json"));
        assertNull(PetEventCodec.decode("{\"type\":\"unknown\"}"));
        assertNull(PetEventCodec.decode("{}"));
    }

    @Test
    void mediaWatchEventContainsAllFields() throws Exception {
        JsonNode n = parse(PetEventCodec.mediaWatch("douyin", 5, "标题《测试》"));
        assertEquals("media_watch", n.path("type").asText());
        assertEquals("douyin", n.path("platform").asText());
        assertEquals(5, n.path("count").asInt());
        assertEquals("标题《测试》", n.path("title").asText());
        // 空标题/负数条数不炸
        JsonNode e = parse(PetEventCodec.mediaWatch("", -1, null));
        assertEquals(0, e.path("count").asInt());
        assertEquals("", e.path("title").asText());
    }

    @Test
    void blogEventContainsKindAndTitle() throws Exception {
        JsonNode n = parse(PetEventCodec.blogEvent("wish", "希望幽幽越来越可爱"));
        assertEquals("blog_event", n.path("type").asText());
        assertEquals("wish", n.path("kind").asText());
        assertEquals("希望幽幽越来越可爱", n.path("title").asText());
        // 空字段不炸
        JsonNode e = parse(PetEventCodec.blogEvent(null, null));
        assertEquals("", e.path("kind").asText());
        assertEquals("", e.path("title").asText());
    }
}
