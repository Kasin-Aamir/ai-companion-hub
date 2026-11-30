package com.zh.service;

import com.zh.service.HealthCheckService.Item;
import com.zh.service.HealthCheckService.Report;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HealthCheckService 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class HealthCheckServiceTest {

    @Test
    void 全部通过才判整卷ok() {
        Report allOk = HealthCheckService.summarize(12L, List.of(
                new Item("napcat", true, "已连", 1),
                new Item("redis", true, "PONG", 2)));
        assertTrue(allOk.ok());
        assertEquals(12L, allOk.totalMs());

        Report oneDown = HealthCheckService.summarize(20L, List.of(
                new Item("napcat", true, "已连", 1),
                new Item("comfyui", false, "Connection refused", 18)));
        assertFalse(oneDown.ok());
        assertEquals("comfyui", oneDown.items().get(1).name());
    }

    @Test
    void 可选frp服务未开不影响整体状态() {
        Report report = HealthCheckService.summarize(20L, List.of(
                new Item("napcat", true, "已连", 1),
                new Item("comfyui", false, "未连接（可选）", 18, true),
                new Item("tts", false, "未连接（可选）", 19, true)));
        assertTrue(report.ok());
    }

    @Test
    void 空项整卷视为ok且保持顺序() {
        assertTrue(HealthCheckService.summarize(0L, List.of()).ok());
        List<Item> items = List.of(
                new Item("a", false, "x", 1),
                new Item("b", true, "y", 2),
                new Item("c", false, "z", 3));
        assertEquals(List.of("a", "b", "c"),
                HealthCheckService.summarize(6L, items).items().stream().map(Item::name).toList());
    }

    @Test
    void http存活映射() {
        assertTrue(HealthCheckService.httpOk(200));
        assertTrue(HealthCheckService.httpOk(302));
        assertFalse(HealthCheckService.httpOk(404));
        assertFalse(HealthCheckService.httpOk(500));
    }
}
