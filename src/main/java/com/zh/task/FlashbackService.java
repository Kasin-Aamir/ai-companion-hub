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
 * 往事重提的素材准备。
 *
 * <p>只取近一周且长度合适的消息，是为了让回忆贴近近期语境，
 * 太久远的内容容易让对话显得突兀。
 */
@Slf4j
@Service
public class FlashbackService {

    private static final int DAY_LIMIT = 200;

    private static final int DAY_WINDOW = 7;

    private final ChatLogMapper chatLogMapper;
    private final QQBotProperties bot;

    public FlashbackService(ChatLogMapper chatLogMapper, QQBotProperties bot) {
        this.chatLogMapper = chatLogMapper;
        this.bot = bot;
    }

    public boolean available() {
        return bot.isFlashbackEnabled()
                && bot.getFlashbackDays() != null
                && !bot.getFlashbackDays().isEmpty();
    }

    public String recall(long userId, LocalDate today, int attempt) {
        if (!available()) return null;
        FlashbackPicker.Params params = FlashbackPicker.sanitize(
                bot.getFlashbackMinLength(), bot.getFlashbackMaxLength(), bot.getFlashbackMaxPick());
        List<Integer> offsets = clampDays(bot.getFlashbackDays());
        if (offsets.isEmpty()) return null;

        try {

            Set<LocalDate> resolved = new LinkedHashSet<>();
            for (int daysAgo : offsets) {
                LocalDate day = resolveDay(userId, today, daysAgo);
                if (day != null) resolved.add(day);
            }
            if (resolved.isEmpty()) return null;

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
            log.warn("[flashback] 历史查询异常（静默降级）: {}", e.getMessage());
            return null;
        }
    }

    public String recall(long userId, LocalDate today) {
        return recall(userId, today, 0);
    }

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

    public String firstMet(long userId, LocalDate today) {
        if (!available()) return null;
        try {
            LocalDateTime first = chatLogMapper.selectFirstChatTime(userId);
            return com.zh.agent.component.FriendshipMath.render(first, today);
        } catch (Exception e) {
            log.warn("[flashback] 首聊查询异常（静默降级）: {}", e.getMessage());
            return null;
        }
    }

    static List<Integer> clampDays(List<Integer> raw) {
        if (raw == null) return List.of();
        return raw.stream()
                .filter(d -> d != null && d >= 1 && d <= 3650)
                .distinct()
                .sorted()
                .toList();
    }
}
