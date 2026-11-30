package com.zh.task;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zh.agent.component.AchievementCatalog;
import com.zh.config.QQBotProperties;
import com.zh.entity.BotAchievement;
import com.zh.entity.ChatLog;
import com.zh.mapper.BotAchievementMapper;
import com.zh.mapper.BotMemoryMapper;
import com.zh.mapper.ChatLogMapper;
import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 成就与任务进度的结算。
 *
 * <p>进度按天与累计两个维度统计，是为了让「每日任务」与「长期成就」
 * 共用一套数据来源，避免重复查询。
 */
@Slf4j
@Service
public class GamificationService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final BotAchievementMapper achievementMapper;
    private final ChatLogMapper chatLogMapper;
    private final BotMemoryMapper memoryMapper;
    private final StateManager stateManager;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;

    private volatile Boolean tableReady;

    public GamificationService(BotAchievementMapper achievementMapper, ChatLogMapper chatLogMapper,
                               BotMemoryMapper memoryMapper, StateManager stateManager,
                               StringRedisTemplate redis, QQBotProperties bot) {
        this.achievementMapper = achievementMapper;
        this.chatLogMapper = chatLogMapper;
        this.memoryMapper = memoryMapper;
        this.stateManager = stateManager;
        this.redis = redis;
        this.bot = bot;
    }

    @Async
    public void onChatRound(long userId, String userMessage) {
        if (!bot.isGamificationEnabled()) return;
        try {
            progressDailyTasks(userId, userMessage);
            evaluateAchievements(userId);
        } catch (Exception e) {
            log.debug("游戏化评估失败（忽略）: {}", e.getMessage());
        }
    }

    private void progressDailyTasks(long userId, String userMessage) {
        String key = taskKey(userId);
        Boolean praise = null;
        for (AchievementCatalog.TaskDef t : AchievementCatalog.TASKS) {
            int increment = switch (t.code()) {
                case "chat5" -> 1;
                case "praise1" -> {
                    if (praise == null) praise = AchievementCatalog.isPraise(userMessage);
                    yield Boolean.TRUE.equals(praise) ? 1 : 0;
                }
                default -> 0;
            };
            if (increment <= 0) continue;
            Long before = redis.opsForHash().increment(key, t.code(), increment);
            redis.expire(key, Duration.ofHours(25));
            if (before != null && before == t.target()) {

                stateManager.applyChange(userId,
                        new com.zh.agent.component.AffectionPolicy.ChangeRequest(
                                com.zh.agent.component.AffectionPolicy.Kind.NORMAL, AchievementCatalog.TASK_REWARD));
                log.info("任务完成: user={} task={}", userId, t.code());
            }
        }
    }

    public Map<String, Long> todayProgress(long userId) {
        Map<Object, Object> raw = redis.opsForHash().entries(taskKey(userId));
        Map<String, Long> out = new HashMap<>();
        for (AchievementCatalog.TaskDef t : AchievementCatalog.TASKS) {
            Object v = raw.get(t.code());
            out.put(t.code(), v == null ? 0L : Long.parseLong(String.valueOf(v)));
        }
        return out;
    }

    private String taskKey(long userId) {
        return "task:" + userId + ":" + LocalDate.now().format(DAY);
    }

    private void evaluateAchievements(long userId) {
        if (!tableReady()) return;
        List<String> unlocked = unlockedCodes(userId);
        if (unlocked.size() >= AchievementCatalog.ACHIEVEMENTS.size()) return;

        long chatCount = chatLogMapper.selectCount(new QueryWrapper<ChatLog>()
                .eq("user_id", userId).eq("role", "user"));
        Long memCount = memoryMapper.selectCount(new QueryWrapper<com.zh.entity.BotMemory>()
                .eq("user_id", userId).eq("archived", com.zh.entity.BotMemory.NOT_ARCHIVED));
        StateSnapshot snap = stateManager.snapshot(userId);

        for (AchievementCatalog.Achievement a : AchievementCatalog.ACHIEVEMENTS) {
            if (unlocked.contains(a.code())) continue;
            long value = switch (a.metric()) {
                case "chat" -> chatCount;
                case "memory" -> memCount == null ? 0 : memCount;
                case "days" -> snap == null ? 0 : snap.getDaysKnown();
                case "affection" -> snap == null ? 0 : snap.getAffection();
                default -> 0;
            };
            if (value >= a.threshold()) {
                unlock(userId, a);
            }
        }
    }

    private void unlock(long userId, AchievementCatalog.Achievement a) {
        try {
            BotAchievement row = new BotAchievement();
            row.setUserId(userId);
            row.setCode(a.code());
            achievementMapper.insert(row);
            log.info("成就解锁: user={} {}({})", userId, a.code(), a.title());
        } catch (Exception e) {

            log.debug("成就写入跳过: {} {}", a.code(), e.getMessage());
        }
    }

    public List<String> unlockedCodes(long userId) {
        if (!tableReady()) return List.of();
        List<String> out = new ArrayList<>();
        for (BotAchievement r : achievementMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BotAchievement>()
                .eq(BotAchievement::getUserId, userId).select(BotAchievement::getCode))) {
            out.add(r.getCode());
        }
        return out;
    }

    public Map<String, String> unlockedAtMap(long userId) {
        Map<String, String> out = new HashMap<>();
        if (!tableReady()) return out;
        for (BotAchievement r : achievementMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BotAchievement>()
                .eq(BotAchievement::getUserId, userId))) {
            out.put(r.getCode(), r.getUnlockedAt() == null ? "" : r.getUnlockedAt().format(DateTimeFormatter.ofPattern("MM-dd HH:mm")));
        }
        return out;
    }

    public void unlockFirstWordsIfNeeded(long userId) {
        if (!bot.isGamificationEnabled() || !tableReady()) return;
        if (unlockedCodes(userId).contains("first_words")) return;
        AchievementCatalog.Achievement a = AchievementCatalog.achievementOf("first_words");
        if (a != null) unlock(userId, a);
    }

    private boolean tableReady() {
        Boolean cached = tableReady;
        if (cached != null) return cached;
        try {
            achievementMapper.selectCount(new QueryWrapper<BotAchievement>().last("LIMIT 1"));
            tableReady = true;
            return true;
        } catch (Exception e) {
            if (isTableMissing(e)) {
                tableReady = false;
                log.warn("bot_achievement 表不存在（未执行 sql/p12_achievement.sql），成就/任务静默停用");
            }
            return false;
        }
    }

    private static boolean isTableMissing(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("doesn't exist")) return true;
        }
        return false;
    }
}
