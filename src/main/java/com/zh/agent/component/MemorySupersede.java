package com.zh.agent.component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 记忆作废序号解析（纯函数，2026-12-07）。
 * <p>
 * 模型在 BOT_META 里用 {@code supersede:[序号]} 指认要作废的历史记忆，
 * 序号是 1-based，对应 Prompt 里【历史记忆】列表的编号。本类只负责把序号
 * 翻译成记忆 id，不做任何 IO——归档动作由 MemoryService 执行。
 * <p>
 * 容错原则：模型给的序号不可信，一律「越界即忽略」而不是抛错或夹取到边界
 * （夹取会误删相邻记忆，比不删危险）。
 */
public final class MemorySupersede {

    private MemorySupersede() {
    }

    /**
     * 序号 → 记忆 id。
     *
     * @param ordinals 模型给的 1-based 序号，可含 null / 重复 / 越界值
     * @param ids      {@code MemoryService.recentMemoryIds} 给出的本轮编号映射，下标 i 对应序号 i+1
     * @return 去重后的 id 列表（保持模型给出的先后顺序）；无有效序号时返回空列表
     */
    public static List<Long> resolve(List<Integer> ordinals, List<Long> ids) {
        if (ordinals == null || ordinals.isEmpty() || ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<Long> target = new LinkedHashSet<>();
        for (Integer ordinal : ordinals) {
            if (ordinal == null) continue;
            int idx = ordinal - 1;
            if (idx < 0 || idx >= ids.size()) continue;
            Long id = ids.get(idx);
            if (id != null) target.add(id);
        }
        return List.copyOf(target);
    }
}
