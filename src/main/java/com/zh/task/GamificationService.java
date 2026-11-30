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
 * 游戏化层：成就 + 每日任务（每轮聊天后异步评估，绝不阻塞回复主流程）。
 *
 * 数据面：成就落 bot_achievement（DDL 缺失整体静默停用，铁律②）；
 * 每日任务计数存 Redis（task:{userId}:{yyyyMMdd}，次日 0 点过期）；
 * 奖励走 StateManager NORMAL 通道（受 R1 单次步长天然防刷）。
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

    /** bot_achievement 表可用性探测（仿 MemoryService：确定性缺表落缓存） */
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

    // ===== 主入口（MessageHandler 每轮聊天后调用）=====

    /** 每轮聊天后评估：累计任务进度 → 检查任务完成发奖励 → 异步检测成就 */
    @Async
    public void onChatRound(long userId, String userMessage) {
        if (!bot.isGamificationEnabled()) return;
        try {
            progressDailyTasks(userId, userMessage);
            evaluateAchievements(userId);
        } catch (Exception e) {
            log.debug("🏅 游戏化评估失败（忽略）: {}", e.getMessage());
        }
    }

    // ===== 每日任务 =====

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
            if (before != null && before == t.target()) { // 恰好达标（边沿触发，只奖一次）
                // 用户定案 2026-11-12：不再私聊推送任务完成提示（奖励照发，进度走 WebUI 查询）
                stateManager.applyChange(userId,
                        new com.zh.agent.component.AffectionPolicy.ChangeRequest(
                                com.zh.agent.component.AffectionPolicy.Kind.NORMAL, AchievementCatalog.TASK_REWARD));
                log.info("🏅 任务完成: user={} task={}", userId, t.code());
            }
        }
    }

    /** 今日任务进度（WebUI/聊天查询用）：code -> 已完成次数 */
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

    // ===== 成就 =====

    /** 全量检测（异步、可重复调用；已解锁的靠 DB 唯一键幂等） */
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

    /** 解锁（静默，不推送 QQ 消息；进度走 WebUI 查询） */
    private void unlock(long userId, AchievementCatalog.Achievement a) {
        try {
            BotAchievement row = new BotAchievement();
            row.setUserId(userId);
            row.setCode(a.code());
            achievementMapper.insert(row);
            log.info("🏅 成就解锁: user={} {}({})", userId, a.code(), a.title());
        } catch (Exception e) {
            // 唯一键冲突 = 已解锁，忽略；其余（缺表等）静默
            log.debug("🏅 成就写入跳过: {} {}", a.code(), e.getMessage());
        }
    }

    /** 已解锁代号列表（表不可用返回空表） */
    public List<String> unlockedCodes(long userId) {
        if (!tableReady()) return List.of();
        List<String> out = new ArrayList<>();
        for (BotAchievement r : achievementMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BotAchievement>()
                .eq(BotAchievement::getUserId, userId).select(BotAchievement::getCode))) {
            out.add(r.getCode());
        }
        return out;
    }

    /** 成就解锁时间（WebUI 用）：code -> yyyy-MM-dd HH:mm */
    public Map<String, String> unlockedAtMap(long userId) {
        Map<String, String> out = new HashMap<>();
        if (!tableReady()) return out;
        for (BotAchievement r : achievementMapper.selectList(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BotAchievement>()
                .eq(BotAchievement::getUserId, userId))) {
            out.put(r.getCode(), r.getUnlockedAt() == null ? "" : r.getUnlockedAt().format(DateTimeFormatter.ofPattern("MM-dd HH:mm")));
        }
        return out;
    }

    /** 首次对话成就即时解锁（注册钩子：用户第一次开聊就给，不等异步轮询） */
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
                log.warn("🏅 bot_achievement 表不存在（未执行 sql/p12_achievement.sql），成就/任务静默停用");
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
