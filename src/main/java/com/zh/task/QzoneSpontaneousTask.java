package com.zh.task;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zh.agent.service.AIService;
import com.zh.config.QQBotProperties;
import com.zh.entity.ChatLog;
import com.zh.mapper.ChatLogMapper;
import com.zh.client.QQMessageSender;
import com.zh.qzone.QzoneAwareness;
import com.zh.qzone.QzoneGate;
import com.zh.qzone.QzonePoster;
import com.zh.qzone.QzoneTexts;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * 自发发说说的定时任务。
 *
 * <p>低概率触发并在安静时段跳过，是为了让自发行为显得自然，
 * 而不是按固定节奏机械发布。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QzoneSpontaneousTask {

    private static final int IMPULSE_PERCENT = 2;

    private static final int WAKE_HOUR = 9;
    private static final int SLEEP_HOUR = 23;

    private static final int QUIET_MINUTES = 45;

    private static final int IMPULSE_JITTER_SECONDS = 360;

    private final AIService aiService;
    private final QQMessageSender sender;
    private final QzonePoster qzonePoster;
    private final QzoneGate qzoneGate;
    private final QzoneAwareness qzoneAwareness;
    private final com.zh.wechat.MomentPoster momentPoster;
    private final QQBotProperties bot;
    private final ChatLogMapper chatLogMapper;
    private final Random random = new Random();

    @Scheduled(cron = "0 */7 * * * ?")
    public void maybePost() {
        try {
            if (!bot.isQzoneEnabled()) {
                return;
            }
            if (sender.skipIfOffline("自发说说")) return;
            int hour = LocalTime.now().getHour();
            if (hour < WAKE_HOUR || hour >= SLEEP_HOUR) {
                return;
            }
            if (random.nextInt(100) >= IMPULSE_PERCENT) {
                return;
            }
            long master = bot.getMasterQq();
            if (master <= 0 || !masterQuietFor(master, QUIET_MINUTES)) {
                return;
            }

            int jitter = random.nextInt(IMPULSE_JITTER_SECONDS + 1);
            CompletableFuture.delayedExecutor(jitter, TimeUnit.SECONDS).execute(() -> {
                try {
                    if (sender.skipIfOffline("自发说说延迟发表")) return;
                    int nowHour = LocalTime.now().getHour();
                    if (nowHour < WAKE_HOUR || nowHour >= SLEEP_HOUR) {
                        return;
                    }
                    if (!masterQuietFor(master, QUIET_MINUTES)) {
                        log.info("自发说说：主人刚说过话，这次算了");
                        return;
                    }
                    QzoneGate.Decision gate = qzoneGate.canSelfPost(QzoneGate.CHANNEL_ZONE);
                    if (!gate.allow()) {
                        log.info("自发说说被闸门拦下（{}）", gate.reason());
                        return;
                    }
                    String content = decideAndGenerate();
                    if (content == null) {
                        log.info("她这会儿不想发说说");
                        return;
                    }
                    if (qzonePoster.post(content)) {
                        qzoneGate.recordPosted(QzoneGate.CHANNEL_ZONE);
                        qzoneAwareness.onPosted(master, content, "自发");
                    }

                    momentPoster.post(content, "自发");
                } catch (Exception e) {
                    log.warn("自发说说异常（静默跳过）: {}", e.getMessage());
                }
            });
        } catch (Exception e) {
            log.warn("自发说说任务异常（静默跳过）: {}", e.getMessage());
        }
    }

    private boolean masterQuietFor(long master, int minutes) {
        QueryWrapper<ChatLog> qw = new QueryWrapper<>();
        qw.eq("user_id", master)
                .eq("role", "user")
                .ne("content", "[系统触发]")
                .orderByDesc("create_time")
                .last("LIMIT 1");
        ChatLog last = chatLogMapper.selectOne(qw);
        if (last == null || last.getCreateTime() == null) {
            return true;
        }
        return Duration.between(last.getCreateTime(), LocalDateTime.now()).toMinutes() >= minutes;
    }

    private String decideAndGenerate() {
        int hour = LocalTime.now().getHour();
        String period = hour < 6 ? "凌晨" : (hour < 12 ? "上午" : (hour < 14 ? "中午" : (hour < 18 ? "下午" : "晚上")));
        String trigger = "（系统提示：现在是" + period + "，你一个人待着。请根据你最近的心情、和主人之间发生的事，"
                + "决定要不要发一条QQ空间说说。如果此刻没什么想分享的，只回复 NO；"
                + "如果想发，直接输出说说正文：第一人称、口语化、像随手发的那样，不超过80个字，"
                + "不要带任何标签、不要@任何人、不要话题号。）";
        try {
            return QzoneTexts.normalize(aiService.generateOffline(bot.getMasterQq(), trigger));
        } catch (Exception e) {
            log.warn("说说内容生成失败: {}", e.getMessage());
            return null;
        }
    }
}
