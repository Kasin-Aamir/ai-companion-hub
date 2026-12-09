package com.zh.task;

import com.zh.agent.component.FlashbackPicker;
import com.zh.config.QQBotProperties;
import com.zh.entity.ChatLog;
import com.zh.mapper.ChatLogMapper;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 回忆杀编排层单测（§16·铁律⑤）：Mock Mapper 验证 recall 全链路——
 * 开关/素材空/异常降级、就近回退选日、同天去重、attempt 换批。
 */
class FlashbackServiceRecallTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 6);
    private static final long UID = 123456789L;

    private static ChatLog log(String role, String content, LocalDate day) {
        ChatLog l = new ChatLog();
        l.setUserId(UID);
        l.setRole(role);
        l.setContent(content);
        l.setCreateTime(day.atTime(12, 0));
        return l;
    }

    private static QQBotProperties props(String days) {
        QQBotProperties p = new QQBotProperties();
        p.setFlashbackEnabled(true);
        p.setFlashbackDays(java.util.Arrays.stream(days.split(",")).map(Integer::parseInt).toList());
        return p;
    }

    @Test
    void unavailableWhenSwitchOffOrDaysEmpty() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        QQBotProperties p = props("7,14");
        p.setFlashbackEnabled(false);
        FlashbackService svc = new FlashbackService(mapper, p);
        assertNull(svc.recall(UID, TODAY), "开关关 → null（不消费回落 LLM）");
        assertFalse(svc.available());

        QQBotProperties p2 = new QQBotProperties();
        p2.setFlashbackEnabled(true);
        p2.setFlashbackDays(List.of());
        FlashbackService svc2 = new FlashbackService(mapper, p2);
        assertNull(svc2.recall(UID, TODAY), "天数空 → null");
        assertFalse(svc2.available());
    }

    @Test
    void recallResolvesNearestDayAndRenders() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        FlashbackService svc = new FlashbackService(mapper, props("7"));

        // 7~13 天前窗口里只有 9 天前有量
        Map<String, Object> row = Map.of("d", TODAY.minusDays(9).toString(), "c", 5L);
        when(mapper.selectDailyCountsBetween(eq(UID), any(), any())).thenReturn(List.of(row));
        ChatLog m1 = log("user", "今天加班到十点，好累啊", TODAY.minusDays(9));
        ChatLog m2 = log("assistant", "辛苦啦，抱抱，早点休息喵～", TODAY.minusDays(9));
        when(mapper.selectByTimeRange(eq(UID), any(), any(), anyInt())).thenReturn(List.of(m1, m2));

        String text = svc.recall(UID, TODAY);
        assertNotNull(text);
        assertTrue(text.contains("9 天前"));
        assertTrue(text.contains("回忆杀"));
    }

    @Test
    void recallNullWhenAllBucketsEmpty() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        FlashbackService svc = new FlashbackService(mapper, props("7,14,30"));
        when(mapper.selectDailyCountsBetween(eq(UID), any(), any())).thenReturn(List.of());
        assertNull(svc.recall(UID, TODAY), "三档窗口全空 → null 回落 LLM");
    }

    @Test
    void recallNullOnMapperException() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        FlashbackService svc = new FlashbackService(mapper, props("7"));
        when(mapper.selectDailyCountsBetween(eq(UID), any(), any()))
                .thenThrow(new RuntimeException("db down"));
        assertNull(svc.recall(UID, TODAY), "查询异常 → 吞掉静默降级");
    }

    @Test
    void duplicateResolvedDaysAreFetchedOnce() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        // 7 和 8 两档窗口都解析到 9 天前（同一天）→ 只应拉一次消息
        FlashbackService svc = new FlashbackService(mapper, props("7,8"));
        Map<String, Object> row = Map.of("d", TODAY.minusDays(9).toString(), "c", 3L);
        when(mapper.selectDailyCountsBetween(eq(UID), any(), any())).thenReturn(List.of(row));
        ChatLog m = log("user", "周末想去爬山，你陪我嘛", TODAY.minusDays(9));
        when(mapper.selectByTimeRange(eq(UID), any(), any(), anyInt())).thenReturn(List.of(m));

        assertNotNull(svc.recall(UID, TODAY));
        org.mockito.Mockito.verify(mapper, org.mockito.Mockito.times(1))
                .selectByTimeRange(eq(UID), any(), any(), anyInt());
    }

    @Test
    void attemptChangesSeedSoRerollCanDiffer() {
        ChatLogMapper mapper = mock(ChatLogMapper.class);
        FlashbackService svc = new FlashbackService(mapper, props("14"));
        Map<String, Object> row = Map.of("d", TODAY.minusDays(14).toString(), "c", 30L);
        when(mapper.selectDailyCountsBetween(eq(UID), any(), any())).thenReturn(List.of(row));
        // 20 条候选只挑 3 条：attempt=0 与 attempt=1 大概率不同批
        java.util.List<ChatLog> logs = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            logs.add(log("user", "第" + i + "条有点长度的候选消息内容" + i, TODAY.minusDays(14)));
        }
        when(mapper.selectByTimeRange(eq(UID), any(), any(), anyInt())).thenReturn(logs);

        List<String> a = List.of(svc.recall(UID, TODAY, 0).split("\n"));
        List<String> b = List.of(svc.recall(UID, TODAY, 1).split("\n"));
        assertNotEquals(a, b, "重摇 attempt 换 seed，两批大概率不同");
    }
}
