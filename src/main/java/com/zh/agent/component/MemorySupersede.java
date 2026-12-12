package com.zh.agent.component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把模型给出的序号映射为要作废的记忆主键。
 *
 * <p>模型只看到编号，不认识数据库主键；越界或空序号直接忽略，防止一次错误的替换请求
 * 连带删掉无关记忆。
 */
public final class MemorySupersede {

    private MemorySupersede() {
    }

    public static List<Long> resolve(List<Integer> ordinals, List<Long> ids) {
        if (ordinals == null || ordinals.isEmpty() || ids == null || ids.isEmpty()) {
            return List.of();
        }
        Set<Long> target = new LinkedHashSet<>();
        for (Integer ordinal : ordinals) {
            if (ordinal == null) continue;
            int idx = ordinal - 1;
            // 编号只在当前这份列表内有效，越界说明模型记错了上下文；
            // 猜一个近似位置去删，比不删危险得多。
            if (idx < 0 || idx >= ids.size()) continue;
            Long id = ids.get(idx);
            if (id != null) target.add(id);
        }
        return List.copyOf(target);
    }
}
