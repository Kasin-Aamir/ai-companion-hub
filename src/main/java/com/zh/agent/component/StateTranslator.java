package com.zh.agent.component;

import com.zh.entity.BotState;

/**
 * 把数值好感度翻译成可读的关系阶段与语气提示。
 *
 * <p>语气描述直接拼进人设提示词，因此这里同时承担「分级」和「给模型的口吻锚点」两个职责。
 */
public class StateTranslator {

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

    public static int levelOf(int affection) {
        // 负数按 0、超过满值按 10：脏数据不能把数组索引打穿。
        return Math.min(10, Math.max(0, affection) / 1000);
    }

    public static String levelWord(int affection) {
        return LEVELS[levelOf(affection)][0];
    }

    public String relationLine(int affection) {
        int lv = levelOf(affection);
        return "【当前关系：" + LEVELS[lv][0] + "】" + LEVELS[lv][1] + "。";
    }

    public static String fatigueWord(int fatigue) {
        if (fatigue < 0) return "未知";
        if (fatigue < 20) return "精神饱满";
        if (fatigue < 50) return "状态正常";
        if (fatigue < 75) return "有点犯困";
        return "困得睁不开眼";
    }

    public static int computeFatigue(int hour, int msgCountToday, long idleHours) {
        // 深夜基础疲劳最高、白天最低；每聊 5 句加 1（封顶 20），静默两小时回血 20，
        // 让「熬夜聊天」和「很久没说话」都能体现在语气上。
        int base = hour <= 6 ? 80 : hour <= 9 ? 45 : hour <= 18 ? 25 : hour <= 22 ? 40 : 65;
        int talk = Math.min(20, Math.floorDiv(Math.max(0, msgCountToday), 5));
        int rest = idleHours >= 2 ? 20 : 0;
        return Math.max(0, Math.min(100, base + talk - rest));
    }

    public String translate(BotState s, int fatigue) {
        StringBuilder sb = new StringBuilder();
        sb.append("【当前状态】你认识主人").append(Math.max(1, s.getDaysKnown()))
                .append("天，今日心情「")
                .append(s.getMoodToday() == null || s.getMoodToday().isBlank() ? "平静" : s.getMoodToday())
                .append("」。");
        sb.append(relationLine(s.getAffection()));
        if (fatigue >= 0) {
            sb.append("【精力状态】你今天").append(fatigueWord(fatigue)).append("。");
            // 只在提示词里说「困」没用，得同时限制长度，回复才会真的变短。
            if (fatigue >= 75) {
                sb.append("回复要极短、软趴趴的，非常想睡觉。");
            } else if (fatigue >= 50) {
                sb.append("回复变短、语气有点懒。");
            }
        }
        return sb.toString();
    }
}
