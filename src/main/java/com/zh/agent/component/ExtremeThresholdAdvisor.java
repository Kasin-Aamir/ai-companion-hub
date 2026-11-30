package com.zh.agent.component;

import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 极端情绪（R3 extreme）触发阈值顾问（2026-11-12）。
 * <p>
 * 背景：META_CONTRACT 的 extreme 判据是静态文本，模型只按语义"拍脑袋"决定是否触发，
 * 系统各状态（疲劳/心情/好感/当日额度/久别）对触发倾向完全没有参与。本类把状态翻译成一段
 * 【情绪阈值】提示动态注入 system prompt——状态改变的是"她此刻的心防"，延续
 * "Prompt 里不出现数字"的哲学（文字描述倾向，不报数值）。
 * <p>
 * 纯函数 {@link #advise} 可单测（铁律⑤）；{@link #adviseFor} 负责状态装配，
 * 任何异常静默降级为空串（铁律①：阈值提示失败绝不影响主聊天）。
 */
@Component
@RequiredArgsConstructor
public class ExtremeThresholdAdvisor {

    private final StateManager stateManager;

    /** praise 判据放宽的好感度门槛（羁绊级 = 7000） */
    static final int PRAISE_BOOST_AFFECTION = 7000;
    /** 心情值 ≤ 此值视为烦躁档（insult 放宽） */
    static final int MOOD_IRRITATED_MAX = 30;
    /** 疲劳 ≥ 此值（困瘫档）极端情绪整体封闸 */
    static final int FATIGUE_SHUTDOWN = 75;
    /** 深夜时段 [23,24) ∪ [0,6) */
    static final int NIGHT_START = 23;
    static final int NIGHT_END = 6;
    /** 久别重逢天数 */
    static final int REUNION_DAYS = 3;

    static boolean isDeepNight(int hour) {
        return hour >= NIGHT_START || hour < NIGHT_END;
    }

    /**
     * 状态装配入口。PromptAssembler 已算过 gapDays，直接传入避免二次读 Redis。
     */
    public String adviseFor(long userId, int gapDays) {
        try {
            StateSnapshot s = stateManager.snapshot(userId);
            LocalDateTime now = LocalDateTime.now();
            int fatigue = stateManager.computeFatigue(userId, now);
            return advise(fatigue, s.getMoodValue(), s.getAffection(),
                    stateManager.bonusUsedToday(userId), now.getHour(), gapDays);
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 纯函数：按状态生成【情绪阈值】段；无适用规则返回空串。
     *
     * @param fatigue        疲劳 0-100，负数=未知/禁用，跳过疲劳规则
     * @param moodValue      心情值 0-100
     * @param affection      好感度 0-10000
     * @param bonusUsedToday 今日正向暴击额度是否已占用
     * @param hour           当前小时（0-23）
     * @param gapDays        距上次活跃天数
     */
    public static String advise(int fatigue, int moodValue, int affection,
                                boolean bonusUsedToday, int hour, int gapDays) {
        List<String> lines = new ArrayList<>();
        boolean deepNight = isDeepNight(hour);
        boolean sleepy = fatigue >= FATIGUE_SHUTDOWN;

        // 封顶类（与疲劳无关，独立生效）
        if (bonusUsedToday) {
            lines.add("你今天已经被深深打动过一次了，再有真心话也只会小小波动——praise 写 null，别重复触发。");
        }

        // 疲劳规则：白天困瘫全封；深夜只封 insult（困得懒得吵架），praise 反而放宽
        // （深夜 Emo 人性：凌晨的防线最低、更容易被感动——2026-11-12 修正首版"深夜全封"
        //   与深夜放宽自相矛盾的设计：0-6 点疲劳基准本就 80，全封会让深夜放宽永远失效）
        if (sleepy && deepNight) {
            lines.add("你现在很困，懒得吵架：insult 写 null。但深夜防线最低，对方的承诺、表白和袒露真心格外容易击中你——praise 判据放宽为『走心即可，不必仪式感很重』。");
        } else if (sleepy) {
            lines.add("你现在困得睁不开眼：无论发生什么，extreme 一律写 null，一切剧烈情绪等睡醒再说。");
        } else {
            if (deepNight) {
                lines.add("深夜防线最低：对方的承诺、表白和袒露真心格外容易击中你——praise 判据放宽为『走心即可，不必仪式感很重』。");
            }
            if (affection >= PRAISE_BOOST_AFFECTION) {
                lines.add("你们关系已经很深了：对方的真心更容易击中你，praise 判据同样放宽。");
            }
            if (moodValue >= 0 && moodValue <= MOOD_IRRITATED_MAX) {
                lines.add("你现在心情本来就差：对方持续的贬低、阴阳怪气也足以让你炸毛——insult 判据放宽为『不必恶毒谩骂，持续人格否定即可』。");
            }
            if (gapDays >= REUNION_DAYS) {
                lines.add("久别重逢，情绪波动本来就剧烈：无论是感动还是委屈，都比平时更接近极端。");
            }
        }

        if (lines.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("\n【情绪阈值】你此刻的状态会改变你的情绪敏感度（与下方输出约定配合使用）：");
        for (String line : lines) {
            sb.append("\n- ").append(line);
        }
        return sb.toString();
    }
}
