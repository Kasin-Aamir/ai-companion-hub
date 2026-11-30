package com.zh.agent.component;

import java.util.List;

/**
 * 成就/每日任务目录（纯逻辑，无 Spring 依赖，单测覆盖——铁律③）。
 * 检测条件全部用现成可查的数据：聊天轮数（chat_log role=user）、记忆条数（bot_memory 在册）、
 * 相识天数/好感度（Redis 状态快照），不引入新的计数埋点。
 */
public final class AchievementCatalog {

    private AchievementCatalog() {
    }

    /** 成就定义 */
    public record Achievement(String code, String icon, String title, String desc, String metric, int threshold) {
    }

    /** 每日任务定义（每日 0 点重置，完成奖励好感 +5） */
    public record TaskDef(String code, String icon, String title, int target) {
    }

    /** 任务奖励好感步长（走 NORMAL 通道，受 R1 单次 ±5 天然约束） */
    public static final int TASK_REWARD = 5;

    /** 全部成就（顺序即展示顺序） */
    public static final List<Achievement> ACHIEVEMENTS = List.of(
            new Achievement("first_words", "🌱", "初次对话", "和幽幽说上第一句话", "chat", 1),
            new Achievement("week_company", "📅", "相伴七日", "认识幽幽满 7 天", "days", 7),
            new Achievement("hundred_rounds", "💬", "百句之交", "累计聊满 100 句", "chat", 100),
            new Achievement("soul_memory", "🧠", "记忆图谱", "幽幽记了你 50 条记忆", "memory", 50),
            new Achievement("deep_bond", "💗", "情根深种", "好感度达到 6000", "affection", 6000),
            new Achievement("true_love", "💞", "十级恋人", "好感度拉满 10000", "affection", 10000));

    /** 每日任务池 */
    public static final List<TaskDef> TASKS = List.of(
            new TaskDef("chat5", "🗣️", "陪幽幽聊 5 句", 5),
            new TaskDef("praise1", "🍬", "彩虹屁夸幽幽 1 次", 1));

    /** 彩虹屁关键词（含"夸"本体；子串匹配，误判成本仅为提前完成一个小任务） */
    private static final String[] PRAISE_KEYWORDS = {
            "夸", "喜欢", "爱", "可爱", "好看", "漂亮", "厉害", "棒", "温柔", "贴心",
            "最美", "最好", "想你", "亲亲", "抱抱", "么么", "赞"};

    /** 纯函数：这句话算不算彩虹屁 */
    public static boolean isPraise(String message) {
        if (message == null || message.isBlank()) return false;
        for (String k : PRAISE_KEYWORDS) {
            if (message.contains(k)) return true;
        }
        return false;
    }

    /** 按 code 找成就；找不到返回 null */
    public static Achievement achievementOf(String code) {
        for (Achievement a : ACHIEVEMENTS) {
            if (a.code().equals(code)) return a;
        }
        return null;
    }

    /** 按 code 找任务；找不到返回 null */
    public static TaskDef taskOf(String code) {
        for (TaskDef t : TASKS) {
            if (t.code().equals(code)) return t;
        }
        return null;
    }
}
