package com.zh.qzone;

import com.zh.config.QQBotProperties;
import com.zh.state.ThrottleStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * QzoneGate 单元测试（PLAN §12，铁律⑤）。
 * 定稿约定（勿当 bug 修）：说说/朋友圈<b>不过免打扰</b>（发动态不打扰人，深夜发更像真人）、
 * <b>没有活跃锁</b>，唯一关卡是自决日上限；Redis 异常保守拦截。
 */
class QzoneGateTest {

    private ThrottleStore store;
    private QQBotProperties bot;
    private QzoneGate gate;

    @BeforeEach
    void setUp() {
        store = mock(ThrottleStore.class);
        bot = new QQBotProperties();
        bot.setQzoneDailyLimit(1);
        gate = new QzoneGate(store, bot);
    }

    @Test
    @DisplayName("未达上限放行；发布成功后记账")
    void allowAndRecord() {
        when(store.qzoneCountToday(QzoneGate.CHANNEL_ZONE)).thenReturn(0);

        QzoneGate.Decision d = gate.canSelfPost(QzoneGate.CHANNEL_ZONE);
        assertTrue(d.allow(), d.reason());

        gate.recordPosted(QzoneGate.CHANNEL_ZONE);
        verify(store).recordQzonePosted(QzoneGate.CHANNEL_ZONE);
    }

    @Test
    @DisplayName("已达当日上限拦截（自决 + 定时共用 qzoneDailyLimit）")
    void dailyLimitBlocks() {
        when(store.qzoneCountToday(QzoneGate.CHANNEL_ZONE)).thenReturn(1); // limit = 1，已发 1 条

        QzoneGate.Decision d = gate.canSelfPost(QzoneGate.CHANNEL_ZONE);
        assertFalse(d.allow());
        assertTrue(d.reason().contains("上限"));
        verify(store, never()).recordQzonePosted(QzoneGate.CHANNEL_ZONE);
    }

    @Test
    @DisplayName("深夜（免打扰时段内）照样放行：发说说/朋友圈不打扰人，定稿约定")
    void quietHoursDoNotApply() {
        // 与 ProactiveGate 不同：这里没有免打扰关卡，23 点后照发。
        // 逻辑上由「无 isQuietHour 调用」保证，此处作为行为回归锚点。
        when(store.qzoneCountToday(QzoneGate.CHANNEL_ZONE)).thenReturn(0);
        bot.setQuietStart(23);
        bot.setQuietEnd(8);

        assertTrue(gate.canSelfPost(QzoneGate.CHANNEL_ZONE).allow());
    }

    @Test
    @DisplayName("Redis 异常保守拦截（宁可不发）")
    void storeFailureBlocks() {
        when(store.qzoneCountToday(QzoneGate.CHANNEL_ZONE)).thenThrow(new RuntimeException("redis down"));

        QzoneGate.Decision d = gate.canSelfPost(QzoneGate.CHANNEL_ZONE);
        assertFalse(d.allow());
        assertTrue(d.reason().contains("异常"));
    }

    @Test
    @DisplayName("limit 配 0：一天一条都不自决发（0 表示禁用自决）")
    void zeroLimitBlocksAll() {
        bot.setQzoneDailyLimit(0);
        when(store.qzoneCountToday(QzoneGate.CHANNEL_ZONE)).thenReturn(0);

        assertFalse(gate.canSelfPost(QzoneGate.CHANNEL_ZONE).allow());
    }
}
