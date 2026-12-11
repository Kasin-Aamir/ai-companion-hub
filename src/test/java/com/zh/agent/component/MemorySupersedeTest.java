package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MemorySupersede 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class MemorySupersedeTest {

    private static final List<Long> IDS = List.of(10L, 20L, 30L);

    @Test
    @DisplayName("正常映射：1-based 序号对应 ids 下标")
    void resolve_basic() {
        assertEquals(List.of(10L), MemorySupersede.resolve(List.of(1), IDS));
        assertEquals(List.of(20L), MemorySupersede.resolve(List.of(2), IDS));
        assertEquals(List.of(30L), MemorySupersede.resolve(List.of(3), IDS));
        assertEquals(List.of(10L, 30L), MemorySupersede.resolve(List.of(1, 3), IDS));
    }

    @Test
    @DisplayName("越界忽略：0、负数、超出长度都不映射（不夹取到边界）")
    void resolve_outOfRange() {
        assertEquals(List.of(), MemorySupersede.resolve(List.of(0), IDS));
        assertEquals(List.of(), MemorySupersede.resolve(List.of(-1), IDS));
        assertEquals(List.of(), MemorySupersede.resolve(List.of(4), IDS));
        assertEquals(List.of(), MemorySupersede.resolve(List.of(99), IDS));

        assertEquals(List.of(20L), MemorySupersede.resolve(List.of(0, 2, 9), IDS));
    }

    @Test
    @DisplayName("重复序号去重，且保持模型给出的先后顺序")
    void resolve_dedupAndOrder() {
        assertEquals(List.of(10L), MemorySupersede.resolve(List.of(1, 1, 1), IDS));
        assertEquals(List.of(30L, 10L), MemorySupersede.resolve(List.of(3, 1), IDS));
        assertEquals(List.of(30L, 10L), MemorySupersede.resolve(List.of(3, 1, 3), IDS));
    }

    @Test
    @DisplayName("null 元素跳过，不影响其余序号")
    void resolve_nullOrdinal() {
        assertEquals(List.of(20L), MemorySupersede.resolve(Arrays.asList(null, 2), IDS));
    }

    @Test
    @DisplayName("ids 中 null 占位不产出（下标仍按原位置计算，不会错位）")
    void resolve_nullIdSlot() {
        List<Long> withHole = Arrays.asList(10L, null, 30L);
        assertEquals(List.of(30L), MemorySupersede.resolve(List.of(2, 3), withHole));
        assertEquals(List.of(10L), MemorySupersede.resolve(List.of(1), withHole));
    }

    @Test
    @DisplayName("空输入：null / 空序号 / 空 ids 一律返回空列表")
    void resolve_emptyInputs() {
        assertTrue(MemorySupersede.resolve(null, IDS).isEmpty());
        assertTrue(MemorySupersede.resolve(List.of(), IDS).isEmpty());
        assertTrue(MemorySupersede.resolve(List.of(1), null).isEmpty());
        assertTrue(MemorySupersede.resolve(List.of(1), List.of()).isEmpty());
    }
}
