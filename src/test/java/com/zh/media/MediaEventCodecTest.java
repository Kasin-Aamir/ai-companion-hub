package com.zh.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * MediaEventCodec 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class MediaEventCodecTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private JsonNode parse(String json) throws Exception {
        return MAPPER.readTree(json);
    }

    @Test
    @DisplayName("pong 固定形态")
    void pongShape() throws Exception {
        assertEquals("pong", parse(MediaEventCodec.pong()).path("type").asText());
    }

    @Test
    @DisplayName("dmSend 指令字段齐全且超长文本被截断")
    void dmSendClampsText() throws Exception {
        String longText = "啊".repeat(500);
        JsonNode node = parse(MediaEventCodec.dmSend("id1", "名字", longText));
        assertEquals("action", node.path("type").asText());
        assertEquals("dm_send", node.path("action").asText());
        assertEquals("id1", node.path("toId").asText());
        assertTrue(node.path("text").asText().length() <= 300);
    }

    @Test
    @DisplayName("limits 数值越界被钳制、配反的已读延迟被交换")
    void limitsClampsAndSwaps() throws Exception {
        JsonNode l = parse(MediaEventCodec.limits(-5, 30, 99999, -1, 5, 0, 30, 12, 4, "擦边", 8))
                .path("limits");
        assertEquals(0, l.path("feedStartHour").asInt());
        assertEquals(23, l.path("feedEndHour").asInt());
        assertEquals(24 * 60, l.path("watchDailyMinutes").asInt());
        assertEquals(0, l.path("watchDailyCount").asInt());
        assertEquals(4, l.path("readDelayMinSec").asInt());
        assertEquals(12, l.path("readDelayMaxSec").asInt());
    }

    @Test
    @DisplayName("ping 解析为 PING 事件")
    void decodePing() {
        MediaEventCodec.MediaEvent e = MediaEventCodec.decode("{\"type\":\"ping\"}");
        assertNotNull(e);
        assertEquals(MediaEventCodec.EventType.PING, e.type());
    }

    @Test
    @DisplayName("status 缺 text 视为非法返回 null")
    void decodeStatusRequiresText() {
        assertNull(MediaEventCodec.decode("{\"type\":\"status\"}"));
        MediaEventCodec.MediaEvent ok = MediaEventCodec.decode("{\"type\":\"status\",\"text\":\"上线啦\"}");
        assertNotNull(ok);
        assertEquals("上线啦", ok.text());
    }

    @Test
    @DisplayName("watch_summary 带视频列表；空列表返回 null")
    void decodeWatchSummary() {
        String payload = "{\"type\":\"watch_summary\",\"platform\":\"douyin\",\"videos\":"
                + "[{\"title\":\"标题\",\"author\":\"作者\",\"durationSec\":30,\"watchedSec\":12,\"liked\":true}],"
                + "\"note\":\"看了个乐子\"}";
        MediaEventCodec.MediaEvent e = MediaEventCodec.decode(payload);
        assertNotNull(e);
        assertEquals(MediaEventCodec.EventType.WATCH_SUMMARY, e.type());
        assertEquals("douyin", e.platform());
        assertEquals(1, e.videos().size());
        assertEquals("标题", e.videos().get(0).title());
        assertTrue(e.videos().get(0).liked());

        assertNull(MediaEventCodec.decode("{\"type\":\"watch_summary\",\"videos\":[]}"));
    }

    @Test
    @DisplayName("dm_message 缺 senderId/text 返回 null，齐全则携带 msgId")
    void decodeDmMessage() {
        assertNull(MediaEventCodec.decode("{\"type\":\"dm_message\",\"text\":\"你好\"}"));
        MediaEventCodec.MediaEvent e = MediaEventCodec.decode(
                "{\"type\":\"dm_message\",\"platform\":\"douyin\",\"senderId\":\"s1\",\"text\":\"在吗\",\"msgId\":\"m9\"}");
        assertNotNull(e);
        assertEquals(MediaEventCodec.EventType.DM_MESSAGE, e.type());
        assertEquals("s1", e.senderId());
        assertEquals("m9", e.msgId());
    }

    @Test
    @DisplayName("非法 JSON / 空 / 未知 type 一律 null")
    void decodeGarbage() {
        assertNull(MediaEventCodec.decode(null));
        assertNull(MediaEventCodec.decode("   "));
        assertNull(MediaEventCodec.decode("不是JSON"));
        assertNull(MediaEventCodec.decode("{\"type\":\"whatever\"}"));
    }
}
