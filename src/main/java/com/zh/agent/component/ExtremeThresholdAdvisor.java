package com.zh.agent.component;

import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 判断当前是否进入「极端情绪」场景并给出触发原因。
 *
 * <p>阈值集中在这里，是为了让「好感极高/心情极差/极度疲惫/深夜/久别重逢」这类
 * 特殊语气的判定只有一处来源，调整体验时不用满仓找条件。
 */
@Component
@RequiredArgsConstructor
public class ExtremeThresholdAdvisor {

    private final StateManager stateManager;

    static final int PRAISE_BOOST_AFFECTION = 7000;

    static final int MOOD_IRRITATED_MAX = 30;

    static final int FATIGUE_SHUTDOWN = 75;

    static final int NIGHT_START = 23;
    static final int NIGHT_END = 6;

    static final int REUNION_DAYS = 3;

    static boolean isDeepNight(int hour) {
        return hour >= NIGHT_START || hour < NIGHT_END;
    }

    public String adviseFor(long userId, int gapDays) {
        try {
            StateSnapshot s = stateManager.snapshot(userId);
            LocalDateTime now = LocalDateTime.now();
            int fatigue = stateManager.computeFatigue(userId, now);
            return advise(fatigue, s.getMoodValue(), s.getAffection(),
                    stateManager.bonusUsedToday(userId), now.getHour(), gapDays);
        } catch (Exception e) {
            // 状态取不到就不加这段提示：极端情绪是锦上添花，不能因为它把整轮回复拖挂。
            return "";
        }
    }

    public static String advise(int fatigue, int moodValue, int affection,
                                boolean bonusUsedToday, int hour, int gapDays) {
        List<String> lines = new ArrayList<>();
        boolean deepNight = isDeepNight(hour);
        boolean sleepy = fatigue >= FATIGUE_SHUTDOWN;

        if (bonusUsedToday) {
            lines.add("你今天已经被深深打动过一次了，再有真心话也只会小小波动——praise 写 null，别重复触发。");
        }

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
