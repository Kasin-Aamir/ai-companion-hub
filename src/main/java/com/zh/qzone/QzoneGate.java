package com.zh.qzone;

import com.zh.config.QQBotProperties;
import com.zh.state.ThrottleStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 空间与朋友圈的发布准入。
 *
 * <p>按渠道分别限频，是因为两个平台的发布频率预期不同，
 * 共用一套阈值会导致其中一个渠道被过度限制。
 */
@Slf4j
@Component
public class QzoneGate {

    public static final String CHANNEL_ZONE = "zone";
    public static final String CHANNEL_MOMENT = "moment";

    private final ThrottleStore throttleStore;
    private final QQBotProperties bot;

    @Autowired
    public QzoneGate(ThrottleStore throttleStore, QQBotProperties bot) {
        this.throttleStore = throttleStore;
        this.bot = bot;
    }

    public Decision canSelfPost(String channel) {
        try {
            int posted = throttleStore.qzoneCountToday(channel);
            int limit = Math.max(0, bot.getQzoneDailyLimit());
            if (posted >= limit) {
                return new Decision(false, "已达当日上限 " + posted + "/" + limit + "（" + channel + "）");
            }
            return new Decision(true, "ok");
        } catch (Exception e) {
            // 与主动消息同一套原则：闸门读不到计数就按「不放行」处理，宁可少发也不刷屏。
            log.warn("说说闸门异常，保守拦截: {}", e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    public void recordPosted(String channel) {
        try {
            throttleStore.recordQzonePosted(channel);
        } catch (Exception e) {
            log.warn("说说计数失败（不影响本次发表）: {}", e.getMessage());
        }
    }

    public record Decision(boolean allow, String reason) {
    }
}
