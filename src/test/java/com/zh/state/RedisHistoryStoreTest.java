package com.zh.state;

import com.zh.state.internal.RedisHistoryStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

/**
 * RedisHistoryStore 单元测试（解耦方案 S2 / 铁律"纯逻辑类必配单测"）：
 * Mock Redis，覆盖截断置顶、语音标记幂等、末条覆盖、readRecent 跳 system + 单条截断。
 */
class RedisHistoryStoreTest {

    private StringRedisTemplate redisTemplate;
    private ValueOperations<String, String> valueOps;
    private RedisHistoryStore store;
    private final ObjectMapper mapper = new ObjectMapper();

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redisTemplate = mock(StringRedisTemplate.class);
        valueOps = mock(ValueOperations.class);
        when(redisTemplate.opsForValue()).thenReturn(valueOps);
        store = new RedisHistoryStore(redisTemplate);
    }

    private void mockRead(String sessionKey, List<Map<String, String>> history) throws Exception {
        when(valueOps.get("chat:history:" + sessionKey))
                .thenReturn(history == null ? null : mapper.writeValueAsString(history));
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, String>> capturedSave(String sessionKey) throws Exception {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(valueOps, atLeastOnce()).set(eq("chat:history:" + sessionKey), captor.capture(),
                eq(1L), eq(TimeUnit.DAYS));
        return mapper.readValue(captor.getValue(), List.class);
    }

    private static Map<String, String> msg(String role, String content) {
        return Map.of("role", role, "content", content);
    }

    // ===== ① 容量裁剪 =====

    @Test
    @DisplayName("超容量从头淘汰（原语义：盲删头部，不豁免 system）")
    void trim_overCapacity() {
        List<Map<String, String>> history = new ArrayList<>();
        history.add(msg("system", "sys"));
        history.add(msg("user", "u0")); // 会被淘汰的最旧一条
        for (int i = 1; i <= 40; i++) {
            history.add(msg("user", "u" + i));
        }

        store.trimToCapacity(history);

        assertEquals(HistoryStore.CAPACITY, history.size());
        assertEquals("u1", history.get(0).get("content")); // sys、u0 已被淘汰
    }

    @Test
    @DisplayName("未超容量且 system 在中部：挪回顶部")
    void trim_movesSystemToHead() {
        List<Map<String, String>> history = new ArrayList<>(List.of(
                msg("user", "u1"),
                msg("system", "sys"),
                msg("user", "u2"),
                msg("assistant", "a")));

        store.trimToCapacity(history);

        assertEquals(4, history.size());
        assertEquals("system", history.get(0).get("role"));
        assertEquals("u1", history.get(1).get("content"));
    }

    @Test
    @DisplayName("无 system 时只做容量淘汰不越界")
    void trim_withoutSystem() {
        List<Map<String, String>> history = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            history.add(msg("user", "u" + i));
        }
        store.trimToCapacity(history);
        assertEquals(HistoryStore.CAPACITY, history.size());
        assertEquals("u5", history.get(0).get("content"));
    }

    // ===== ② 语音标记 =====

    @Test
    @DisplayName("markLastAssistantAsVoice：给最后一条 assistant 加标记并落库")
    void markVoice_appendsMark() throws Exception {
        mockRead("p1", new ArrayList<>(List.of(
                msg("user", "hi"), msg("assistant", "哼"))));

        assertTrue(store.markLastAssistantAsVoice("p1"));

        List<Map<String, String>> saved = capturedSave("p1");
        assertEquals(HistoryStore.VOICE_HISTORY_MARK + "哼",
                saved.get(saved.size() - 1).get("content"));
    }

    @Test
    @DisplayName("markLastAssistantAsVoice：已带标记不重复添加（幂等）")
    void markVoice_idempotent() throws Exception {
        mockRead("p1", new ArrayList<>(List.of(
                msg("assistant", HistoryStore.VOICE_HISTORY_MARK + "哼"))));

        assertFalse(store.markLastAssistantAsVoice("p1"));
        verify(valueOps, never()).set(anyString(), anyString(), eq(1L), eq(TimeUnit.DAYS));
    }

    @Test
    @DisplayName("markLastAssistantAsVoice：倒序跳过尾部 user，标记最后一条 assistant")
    void markVoice_skipsTrailingUsers() throws Exception {
        mockRead("p1", new ArrayList<>(List.of(
                msg("assistant", "a"), msg("user", "u"), msg("user", "u2"))));

        assertTrue(store.markLastAssistantAsVoice("p1"));

        List<Map<String, String>> saved = capturedSave("p1");
        assertEquals(HistoryStore.VOICE_HISTORY_MARK + "a", saved.get(0).get("content"));
    }

    @Test
    @DisplayName("markLastAssistantAsVoice：没有 assistant 记录时静默返回 false")
    void markVoice_noAssistant() throws Exception {
        mockRead("p1", new ArrayList<>(List.of(
                msg("user", "u"), msg("user", "u2"))));

        assertFalse(store.markLastAssistantAsVoice("p1"));
    }

    // ===== ③ 末条覆盖 / 追加 =====

    @Test
    @DisplayName("overwriteLastAssistant：替换最后一条（无论角色）")
    void overwriteLast() throws Exception {
        mockRead("p1", new ArrayList<>(List.of(
                msg("user", "q"), msg("assistant", "old"))));

        assertTrue(store.overwriteLastAssistant("p1", "new"));

        List<Map<String, String>> saved = capturedSave("p1");
        assertEquals(2, saved.size());
        assertEquals("new", saved.get(1).get("content"));
    }

    @Test
    @DisplayName("appendAssistant：历史不存在时不创建（保留主动消息原语义）")
    void append_noHistory() throws Exception {
        mockRead("p1", null);
        assertFalse(store.appendAssistant("p1", "x"));
        verify(valueOps, never()).set(anyString(), anyString(), eq(1L), eq(TimeUnit.DAYS));
    }

    // ===== ④ readRecent =====

    @Test
    @DisplayName("readRecent：跳过 system、单条截断、限量")
    void readRecent_truncates() {
        String longContent = "a".repeat(400);
        // 可变列表供 store 序列化
        List<Map<String, String>> history = new ArrayList<>(List.of(
                msg("system", "sys"),
                msg("user", longContent),
                msg("assistant", "ok")));

        when(valueOps.get(anyString())).thenAnswer(inv -> {
            try {
                return new ObjectMapper().writeValueAsString(history);
            } catch (Exception e) {
                return null;
            }
        });

        List<Map<String, String>> recent = store.readRecent("p1", 20, 300);
        assertEquals(2, recent.size());
        assertEquals(301, recent.get(0).get("content").length()); // 300 字 + "…"
        assertEquals("ok", recent.get(1).get("content"));
    }

    @Test
    @DisplayName("readRecent：Redis 异常返回空列表不抛")
    void readRecent_redisDown() {
        when(valueOps.get(anyString())).thenThrow(new RuntimeException("down"));
        assertTrue(store.readRecent("p1", 20, 300).isEmpty());
    }

    /**
     * 回归测试（2026-12-02）：历史超过 maxTurns 时必须取「最近」的，不是「最旧」的。
     * 原实现从 index 0 正向取，CAPACITY=40 / RECENT_TURNS=20 时会拿到最老的 20 条。
     */
    @Test
    @DisplayName("readRecent：超量时取尾部最近的 maxTurns 条（回归：曾取成最旧）")
    void readRecent_takesTail() throws Exception {
        List<Map<String, String>> history = new ArrayList<>();
        history.add(msg("system", "sys"));
        for (int i = 1; i <= 30; i++) {
            history.add(msg("user", "u" + i));
            history.add(msg("assistant", "a" + i));
        }
        mockRead("p1", history);

        List<Map<String, String>> recent = store.readRecent("p1", 4, 300);

        assertEquals(4, recent.size());
        // 最近 4 条 = u29,a29,u30,a30，且保持时间正序
        assertEquals("u29", recent.get(0).get("content"));
        assertEquals("a29", recent.get(1).get("content"));
        assertEquals("u30", recent.get(2).get("content"));
        assertEquals("a30", recent.get(3).get("content"));
    }
}
