package com.zh.agent.component;

import com.zh.entity.BotState;

/**
 * 状态翻译器（P1 纯函数，PLAN §1.7）
 * <p>
 * 好感度 11 档 + 疲劳 4 档 + 心情 → Prompt 注入文案。
 * 铁律（验收标准 §1.11-1）：输出<b>不含任何好感度/疲劳度数字</b>，只有等级词与语气描述。
 */
public class StateTranslator {

    /** 11 档关系字典：level -> {等级词, 语气描述}，与 PLAN §1.7 表一一对应 */
    private static final String[][] LEVELS = {
            {"厌恶", "她极度反感这个人，说话阴阳怪气"},
            {"礼貌/冷淡", "她客客气气，保持距离"},
            {"友好/默契", "她温和尽职，对你有专属感"},
            {"熟络", "她放下防备，偶尔开开玩笑"},
            {"挚友", "她信任你，会主动关心你的情绪"},
            {"知己", "她懂你的欲言又止，已经开始依赖你"},
            {"专属", "她对你有占有欲，不喜欢别人介入你们之间"},
            {"羁绊", "她以你为中心，患得患失"},
            {"灵魂伴侣", "她嘴上依旧嫌弃你，但行动诚实得藏不住在意"},
            {"唯一", "她嘴硬着不肯承认，却已经对你毫无保留"},
            {"永恒", "你已经是她世界的默认设置，嫌弃是她表达爱的方式"}
    };

    /** 好感度 → 等级（0-10，每 1000 分一档） */
    public static int levelOf(int affection) {
        return Math.min(10, Math.max(0, affection) / 1000);
    }

    /** 好感度 → 等级词（桌宠状态栏显示用，PLAN §11；与 Prompt 注入同一字典） */
    public static String levelWord(int affection) {
        return LEVELS[levelOf(affection)][0];
    }

    /** 关系一句话，形如：【当前关系：知己】她懂你的欲言又止，已经开始依赖你。 */
    public String relationLine(int affection) {
        int lv = levelOf(affection);
        return "【当前关系：" + LEVELS[lv][0] + "】" + LEVELS[lv][1] + "。";
    }

    /** 疲劳档：0-19 精神 / 20-49 正常 / 50-74 犯困 / 75+ 睁不开眼 */
    public static String fatigueWord(int fatigue) {
        if (fatigue < 0) return "未知";
        if (fatigue < 20) return "精神饱满";
        if (fatigue < 50) return "状态正常";
        if (fatigue < 75) return "有点犯困";
        return "困得睁不开眼";
    }

    /**
     * 疲劳度纯算式（PLAN §1.4，算出来直接用、不存储）：
     * clamp(时段基准 + min(20, 当日消息数/5) - (空闲≥2h ? 20 : 0), 0, 100)
     * 时段基准：00-06→80  07-09→45  10-18→25  19-22→40  23→65
     */
    public static int computeFatigue(int hour, int msgCountToday, long idleHours) {
        int base = hour <= 6 ? 80 : hour <= 9 ? 45 : hour <= 18 ? 25 : hour <= 22 ? 40 : 65;
        int talk = Math.min(20, Math.floorDiv(Math.max(0, msgCountToday), 5));
        int rest = idleHours >= 2 ? 20 : 0;
        return Math.max(0, Math.min(100, base + talk - rest));
    }

    /**
     * 状态整体翻译：相识天数 + 心情词 + 关系档 + 疲劳档。
     *
     * @param fatigue 疲劳度 0-100；负数表示禁用/未知，跳过疲劳行
     */
    public String translate(BotState s, int fatigue) {
        StringBuilder sb = new StringBuilder();
        sb.append("【当前状态】你认识主人").append(Math.max(1, s.getDaysKnown()))
                .append("天，今日心情「")
                .append(s.getMoodToday() == null || s.getMoodToday().isBlank() ? "平静" : s.getMoodToday())
                .append("」。");
        sb.append(relationLine(s.getAffection()));
        if (fatigue >= 0) {
            sb.append("【精力状态】你今天").append(fatigueWord(fatigue)).append("。");
            if (fatigue >= 75) {
                sb.append("回复要极短、软趴趴的，非常想睡觉。");
            } else if (fatigue >= 50) {
                sb.append("回复变短、语气有点懒。");
            }
        }
        return sb.toString();
    }
}
