package com.zh.agent.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.agent.component.ResponseParser;
import com.zh.agent.service.MemoryService;
import com.zh.state.StateManager;
import com.zh.entity.MemoryItem;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * ResponseParser 单元测试：不依赖 Spring/Redis/MySQL，纯逻辑验证
 */
class ResponseParserTest {

    private MemoryService memoryService;
    private StateManager stateManager;
    private ResponseParser parser;

    @BeforeEach
    void setUp() {
        memoryService = mock(MemoryService.class);
        stateManager = mock(StateManager.class);
        parser = new ResponseParser(new ObjectMapper(), memoryService, stateManager);
    }

    @Test
    @DisplayName("标准格式：<!--BOT_META {...} --> 被完整剥离，正文保留")
    void stripMeta_standard() {
        String raw = "切，本小姐才没有想你 [shy]<!--BOT_META {\"remember\":[],\"state_delta\":{}} -->";
        String clean = parser.stripMeta(raw);
        assertEquals("切，本小姐才没有想你 [shy]", clean);
        assertFalse(clean.contains("BOT_META"));
    }

    @Test
    @DisplayName("变形1：模型忘写闭合 --> 也能剥干净")
    void stripMeta_unclosed() {
        String raw = "哼，笨蛋。\n<!--BOT_META {\"remember\":[],\"state_delta\":{\"affection\":1}}";
        String clean = parser.stripMeta(raw);
        assertFalse(clean.contains("BOT_META"));
        assertFalse(clean.contains("affection"));
        assertEquals("哼，笨蛋。", clean);
    }

    @Test
    @DisplayName("变形2：行内元数据被剥离，周围正文保留且不再含 BOT_META")
    void stripMeta_inlineEcho() {
        String raw = "哈？你在说什么。\n规则：回复末尾要加 <!--BOT_META {\"remember\":[]} --> 哦";
        String clean = parser.stripMeta(raw);
        assertFalse(clean.contains("BOT_META"));
        assertTrue(clean.startsWith("哈？你在说什么。"));
    }

    @Test
    @DisplayName("extractMetaJson：字符串内含转义引号也能正确配对提取")
    void extractMetaJson_escapedQuotes() {
        String raw = "正文<!--BOT_META {\"remember\":[{\"type\":\"fact_user\","
                + "\"content\":\"主人说\\\"晚安\\\"\",\"tags\":[\"作息\"],\"importance\":4}],"
                + "\"state_delta\":{\"affection\":2}} -->";
        String json = parser.extractMetaJson(raw);
        assertNotNull(json);
        assertDoesNotThrow(() -> new ObjectMapper().readTree(json));
    }

    @Test
    @DisplayName("processReply：记忆落库 + 好感度夹取到 ±5 走日常通道 + 心情更新")
    void processReply_appliesMeta() {
        String raw = "知道了啦 [daily]<!--BOT_META {\"remember\":[{\"type\":\"fact_user\","
                + "\"content\":\"主人喜欢咖啡\",\"tags\":[\"饮品\"],\"importance\":3}],"
                + "\"state_delta\":{\"affection\":99,\"mood_today\":\"得意\"}} -->";

        String clean = parser.processReply(10001L, raw).text();

        assertEquals("知道了啦 [daily]", clean);
        verify(memoryService).saveMemories(eq(10001L), any(List.class));
        // 99 被夹取为 5，走 updateStateFromMeta 日常通道（P1：AffectionPolicy 内再按 R1~R4 结算）
        verify(stateManager).updateStateFromMeta(eq(10001L), eq(Map.of("affection", 5)));
        verify(stateManager).updateMood(eq(10001L), eq("得意"));
    }

    @Test
    @DisplayName("processReply：extreme 非空时走极端通道，忽略本次 affection")
    void processReply_extremeChannel() {
        String raw = "呜呜你真好 [shy]<!--BOT_META {\"remember\":[],"
                + "\"state_delta\":{\"affection\":5,\"extreme\":\"praise\"}} -->";

        String clean = parser.processReply(10001L, raw).text();

        assertEquals("呜呜你真好 [shy]", clean);
        verify(stateManager).updateStateFromMeta(eq(10001L), eq(Map.of("extreme", "praise")));
        verify(stateManager, never()).updateStateFromMeta(anyLong(), argThat(m -> m.containsKey("affection")));
    }

    @Test
    @DisplayName("processReply：无元数据时原样返回，不触发任何落库")
    void processReply_noMeta() {
        String clean = parser.processReply(10001L, "哼，无聊。").text();
        assertEquals("哼，无聊。", clean);
        verifyNoInteractions(memoryService, stateManager);
    }

    @Test
    @DisplayName("processReply：JSON 非法时仍返回干净正文，落库失败不影响回复")
    void processReply_brokenJson() {
        String raw = "正文在这<!--BOT_META {remember: 残缺的json";
        String clean = parser.processReply(10001L, raw).text();
        assertFalse(clean.contains("BOT_META"));
        verify(memoryService, never()).saveMemories(anyLong(), any());
        verify(stateManager, never()).updateStateFromMeta(anyLong(), any());
    }

    @Test
    @DisplayName("processReply：剥离后正文为空时，从原文抢救可见文本")
    void processReply_salvage() {
        String raw = "<!--BOT_META {\"remember\":[],\"state_delta\":{}} -->\n真正的回复在这";
        String clean = parser.processReply(10001L, raw).text();
        // salvageFallback 会取到未被误杀的可见行
        assertEquals("真正的回复在这", clean);
    }

    @Test
    @DisplayName("processReply（P5）：BOT_META.tts 参数随 ReplyResult 带出，非法值被清洗")
    void processReply_carriesTtsParam() {
        String raw = "好啊 [happy]<!--BOT_META {\"remember\":[],\"state_delta\":{},"
                + "\"tts\":{\"voice\":\"zh-CN-XiaoxiaoNeural\",\"speed\":9.9,\"pitch\":0.1}} -->";

        com.zh.agent.component.ReplyResult r = parser.processReply(10001L, raw);

        assertEquals("好啊 [happy]", r.text());
        assertEquals("zh-CN-XiaoxiaoNeural", r.tts().voice());
        assertEquals(2.0, r.tts().speed(), 1e-9);   // clamp 上界
        assertEquals(0.5, r.tts().pitch(), 1e-9);   // clamp 下界
    }

    @Test
    @DisplayName("processReply（P5）：无 tts 字段时返回 EMPTY，正文不受影响")
    void processReply_noTts() {
        com.zh.agent.component.ReplyResult r = parser.processReply(10001L, "嗯。<!--BOT_META {\"remember\":[]} -->");
        assertEquals("嗯。", r.text());
        assertTrue(r.tts().isEmpty());
    }

    @Test
    @DisplayName("MemoryItem：BOT_META JSON 能正确反序列化")
    void deserialize_memoryItem() throws Exception {
        String json = "{\"remember\":[{\"type\":\"promise\",\"content\":\"周末陪主人Debug\","
                + "\"tags\":[\"约定\"],\"importance\":5}],\"state_delta\":{\"affection\":3}}";
        var meta = new ObjectMapper().readValue(json, com.zh.entity.BotMeta.class);
        assertEquals(1, meta.getRemember().size());
        MemoryItem item = meta.getRemember().get(0);
        assertEquals("promise", item.getType());
        assertEquals(5, item.getImportance());
        assertEquals(3, meta.getStateDelta().getAffection());
    }
}
