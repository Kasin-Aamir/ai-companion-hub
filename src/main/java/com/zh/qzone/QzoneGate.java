package com.zh.qzone;

import com.zh.config.QQBotProperties;
import com.zh.state.ThrottleStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 说说/朋友圈自决发表闸门（PLAN §12）。
 * <p>
 * 与 {@link com.zh.task.ProactiveGate} 的差异<b>刻意保持显式，勿当 bug 修</b>：
 * <ul>
 *   <li><b>不过免打扰时段</b>：免打扰是"主动私聊消息"的死命令（怕深夜吵到主人）；
 *       说说/朋友圈发在她自己的空间/朋友圈里，主人刷到才看到，不推送不打扰，
 *       深夜发一条反而更像真人。2026-11-03 用户定稿。</li>
 *   <li><b>没有活跃锁</b>：主人刚说完话她反而更想发一条，这不是插嘴。</li>
 *   <li><b>只过日上限</b>：自决 + 定时按渠道共用（说说/朋友圈各自独立）；
 *       主人指令<b>不过闸</b>（显式指令不算自决）。</li>
 * </ul>
 * Redis 不可用一律拦截（宁可不发，同 ProactiveGate 死命令）。
 * 配 {@code QzoneGateTest}（铁律⑤）。
 */
@Slf4j
@Component
public class QzoneGate {

    /** 渠道：QQ说说（zone）/ 微信朋友圈（moment），各自独立日上限（PLAN §12/§13） */
    public static final String CHANNEL_ZONE = "zone";
    public static final String CHANNEL_MOMENT = "moment";

    private final ThrottleStore throttleStore;
    private final QQBotProperties bot;

    /** Spring 用这个构造器；多构造器必须显式 @Autowired（同 ProactiveGate） */
    @Autowired
    public QzoneGate(ThrottleStore throttleStore, QQBotProperties bot) {
        this.throttleStore = throttleStore;
        this.bot = bot;
    }

    /**
     * 自决发表前统一判定（唯一关卡：按渠道的日上限；免打扰/活跃锁刻意不设，见类注释）。
     *
     * @param channel {@link #CHANNEL_ZONE} 或 {@link #CHANNEL_MOMENT}
     */
    public Decision canSelfPost(String channel) {
        try {
            int posted = throttleStore.qzoneCountToday(channel);
            int limit = Math.max(0, bot.getQzoneDailyLimit());
            if (posted >= limit) {
                return new Decision(false, "已达当日上限 " + posted + "/" + limit + "（" + channel + "）");
            }
            return new Decision(true, "ok");
        } catch (Exception e) {
            log.warn("🚫 说说闸门异常，保守拦截: {}", e.getMessage());
            return new Decision(false, "闸门异常（Redis 不可用？）：" + e.getMessage());
        }
    }

    /** 发表成功后记账（失败只记日志，不影响已发出去的内容） */
    public void recordPosted(String channel) {
        try {
            throttleStore.recordQzonePosted(channel);
        } catch (Exception e) {
            log.warn("📅 说说计数失败（不影响本次发表）: {}", e.getMessage());
        }
    }

    /** 判定结果：reason 仅用于日志 */
    public record Decision(boolean allow, String reason) {
    }
}
