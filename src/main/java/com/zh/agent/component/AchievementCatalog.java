package com.zh.agent.component;

import java.util.List;

/**
 * 成就与每日任务的静态定义表。
 *
 * <p>阈值写死在代码而非落库，是为了让判定不引入额外查询：进度值由调用方汇总后传入，
 * 这里只负责「定义」与「按编码回查」。
 */
public final class AchievementCatalog {

    private AchievementCatalog() {
    }

    /** 成就定义：metric 指向进度来源，threshold 为达成阈值。 */
    public record Achievement(String code, String icon, String title, String desc, String metric, int threshold) {
    }

    /** 每日任务定义：target 为所需完成次数。 */
    public record TaskDef(String code, String icon, String title, int target) {
    }

    /** 每完成一项任务发放的好感度奖励。 */
    // 固定奖励不随配置漂移：同一任务在不同时间发放的分值必须一致，否则历史账对不上。
    public static final int TASK_REWARD = 5;

    public static final List<Achievement> ACHIEVEMENTS = List.of(
            new Achievement("first_words", "🌱", "初次对话", "和幽幽说上第一句话", "chat", 1),
            new Achievement("week_company", "📅", "相伴七日", "认识幽幽满 7 天", "days", 7),
            new Achievement("hundred_rounds", "💬", "百句之交", "累计聊满 100 句", "chat", 100),
            new Achievement("soul_memory", "🧠", "记忆图谱", "幽幽记了你 50 条记忆", "memory", 50),
            new Achievement("deep_bond", "💗", "情根深种", "好感度达到 6000", "affection", 6000),
            new Achievement("true_love", "💞", "十级恋人", "好感度拉满 10000", "affection", 10000));

    public static final List<TaskDef> TASKS = List.of(
            new TaskDef("chat5", "🗣️", "陪幽幽聊 5 句", 5),
            new TaskDef("praise1", "🍬", "彩虹屁夸幽幽 1 次", 1));

    /** 夸赞关键词：只做包含判断，宁可宽松识别，避免用户真夸了却没记上。 */
    private static final String[] PRAISE_KEYWORDS = {
            "夸", "喜欢", "爱", "可爱", "好看", "漂亮", "厉害", "棒", "温柔", "贴心",
            "最美", "最好", "想你", "亲亲", "抱抱", "么么", "赞"};

    public static boolean isPraise(String message) {
        if (message == null || message.isBlank()) return false;
        for (String k : PRAISE_KEYWORDS) {
            if (message.contains(k)) return true;
        }
        return false;
    }

    public static Achievement achievementOf(String code) {
        for (Achievement a : ACHIEVEMENTS) {
            if (a.code().equals(code)) return a;
        }
        return null;
    }

    public static TaskDef taskOf(String code) {
        for (TaskDef t : TASKS) {
            if (t.code().equals(code)) return t;
        }
        return null;
    }
}
