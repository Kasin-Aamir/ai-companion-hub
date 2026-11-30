package com.zh.task;

import com.zh.agent.component.FlashbackPicker;
import com.zh.config.QQBotProperties;
import com.zh.entity.ChatLog;
import com.zh.mapper.ChatLogMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * 回忆杀（§16 时光回忆）：按配置的「N 天前」档位挖历史消息，经 FlashbackPicker
 * 纯逻辑过滤/去重/取样后渲染成聊天文案。
 * <p>
 * 就近回退：精确 N 天前可能没消息（库年轻/断聊），从 N 天前起向后找 7 天窗口内
 * 最近一个有消息的日子（`FlashbackPicker.nearestActiveDay`）；两档解析到同一天自动去重。
 * <p>
 * 降级死命令：开关关 / 天数列表空 / 窗口内全无素材 / 查询异常 → 返回 null，
 * 调用方不消费消息、自然回落 LLM；绝不阻塞聊天主流程（仿 GamificationService）。
 */
@Slf4j
@Service
public class FlashbackService {

    /** 单天查询上限：一天的聊天量撑死几百条，200 足够且有界 */
    private static final int DAY_LIMIT = 200;

    /** 就近回退窗口（N 天前 → N+6 天前） */
    private static final int DAY_WINDOW = 7;

    private final ChatLogMapper chatLogMapper;
    private final QQBotProperties bot;

    public FlashbackService(ChatLogMapper chatLogMapper, QQBotProperties bot) {
        this.chatLogMapper = chatLogMapper;
        this.bot = bot;
    }

    /** 指令是否可用（开关 + 天数列表都就位才消费消息） */
    public boolean available() {
        return bot.isFlashbackEnabled()
                && bot.getFlashbackDays() != null
                && !bot.getFlashbackDays().isEmpty();
    }

    /**
     * 拉取并渲染回忆文案；没有可用素材返回 null（调用方回落 LLM）。
     * seed = userId + epochDay + attempt*7919：同人同天问几遍结果恒定（同 §15 约定），
     * attempt 递增（"再来点"重摇）才换一批。
     */
    public String recall(long userId, LocalDate today, int attempt) {
        if (!available()) return null;
        FlashbackPicker.Params params = FlashbackPicker.sanitize(
                bot.getFlashbackMinLength(), bot.getFlashbackMaxLength(), bot.getFlashbackMaxPick());
        List<Integer> offsets = clampDays(bot.getFlashbackDays());
        if (offsets.isEmpty()) return null;

        try {
            // ① 每档就近回退解析出具体日期（去重，保序）
            Set<LocalDate> resolved = new LinkedHashSet<>();
            for (int daysAgo : offsets) {
                LocalDate day = resolveDay(userId, today, daysAgo);
                if (day != null) resolved.add(day);
            }
            if (resolved.isEmpty()) return null;

            // ② 逐日拉消息；daysAgo 以解析日重新计算（渲染时间线用真实天数）
            List<ChatLog> candidates = new ArrayList<>();
            List<Integer> daysAgoOf = new ArrayList<>();
            for (LocalDate day : resolved) {
                LocalDateTime start = day.atStartOfDay();
                List<ChatLog> dayLogs = chatLogMapper.selectByTimeRange(
                        userId, start, start.plusDays(1), DAY_LIMIT);
                int realDaysAgo = (int) (today.toEpochDay() - day.toEpochDay());
                for (ChatLog l : dayLogs) {
                    candidates.add(l);
                    daysAgoOf.add(realDaysAgo);
                }
            }
            if (candidates.isEmpty()) return null;

            long seed = userId * 31 + today.toEpochDay() + Math.max(0, attempt) * 7919L;
            List<FlashbackPicker.Picked> picked = FlashbackPicker.pick(candidates, daysAgoOf, params, seed);
            return FlashbackPicker.render(picked);
        } catch (Exception e) {
            log.warn("📖 [flashback] 历史查询异常（静默降级）: {}", e.getMessage());
            return null;
        }
    }

    /** 兼容旧签名：attempt=0（首次翻牌） */
    public String recall(long userId, LocalDate today) {
        return recall(userId, today, 0);
    }

    /** 解析某档「N 天前」实际取哪一天：区间日计数一次查回，纯函数就近回退 */
    private LocalDate resolveDay(long userId, LocalDate today, int daysAgo) {
        LocalDateTime start = today.minusDays(daysAgo + (long) DAY_WINDOW - 1).atStartOfDay();
        LocalDateTime end = today.minusDays(daysAgo - 1L).atStartOfDay();
        List<Map<String, Object>> rows = chatLogMapper.selectDailyCountsBetween(userId, start, end);
        Map<LocalDate, Long> counts = new TreeMap<>();
        for (Map<String, Object> r : rows) {
            Object d = r.get("d"), c = r.get("c");
            if (d == null || c == null) continue;
            try {
                counts.put(LocalDate.parse(d.toString()), ((Number) c).longValue());
            } catch (Exception ignored) {
            }
        }
        return FlashbackPicker.nearestActiveDay(counts, today, daysAgo, DAY_WINDOW);
    }

    /**
     * 「我们认识多久了」：chat_log 最早一条消息算相识天数；无记录返回 null（回落 LLM）。
     * 挂同一开关 flashbackEnabled（回忆杀家族，§16）。
     */
    public String firstMet(long userId, LocalDate today) {
        if (!available()) return null;
        try {
            LocalDateTime first = chatLogMapper.selectFirstChatTime(userId);
            return com.zh.agent.component.FriendshipMath.render(first, today);
        } catch (Exception e) {
            log.warn("💬 [flashback] 首聊查询异常（静默降级）: {}", e.getMessage());
            return null;
        }
    }

    /** 天数 clamp 到 [1,3650] 且去重排序（近的在前，渲染时间线更顺） */
    static List<Integer> clampDays(List<Integer> raw) {
        if (raw == null) return List.of();
        return raw.stream()
                .filter(d -> d != null && d >= 1 && d <= 3650)
                .distinct()
                .sorted()
                .toList();
    }
}
