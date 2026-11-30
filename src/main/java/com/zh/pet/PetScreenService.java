package com.zh.pet;

import com.zh.config.QQBotProperties;
import com.zh.handler.ReplyTagParser;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 桌宠屏幕偷看（PLAN §11.8）：桌宠截屏 → 视觉模型读屏 → 幽幽吐槽 → 桌宠气泡。
 * <p>
 * 复用 {@code AIService.getVisionReply}（data URI 直传，视觉描述后走 proactive 生成链，
 * 历史与记忆与聊天共用）；推送复用 {@link PetPushService#onReply}（气泡 + 状态同步）。
 * <p>
 * 限流（防 token 失控）：每日上限 + 两次最小间隔；手动触发（右键菜单）可越过最小间隔但
 * 不越过每日上限。超限静默丢弃（桌宠无感知，不弹错）。
 * 全程吞异常：看屏失败绝不影响聊天主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PetScreenService {

    /** 给视觉链路的吐槽指令（拼在用户消息里，随历史落库） */
    static final String SCREEN_HINT =
            "（系统提示：主人主动让你看了他现在的电脑屏幕截图。请根据截图里能看到的具体内容"
                    + "（在做什么/看的什么/玩的什么/写的什么代码）自然地吐槽或点评一句，要具体、口语化、简短，可以傲娇）";

    private final QQBotProperties bot;
    private final com.zh.agent.service.AIService aiService;
    private final PetPushService pushService;
    private final ReplyTagParser tagParser = new ReplyTagParser();

    /** 限流状态（JVM 内存即可，单实例 bot） */
    private final AtomicLong lastScreenAt = new AtomicLong(0);
    private final AtomicReference<LocalDate> countDate = new AtomicReference<>(LocalDate.now());
    private final AtomicLong screenCountToday = new AtomicLong(0);

    public void handleScreen(long userId, String imageBase64, boolean force) {
        if (!bot.isPetEnabled() || imageBase64 == null || imageBase64.isBlank()) {
            return;
        }
        long now = System.currentTimeMillis();
        LocalDate today = LocalDate.now();
        if (!today.equals(countDate.get())) {
            countDate.set(today);
            screenCountToday.set(0);
        }
        if (screenCountToday.incrementAndGet() > bot.getPetScreenDailyLimit()) {
            log.info("👀 屏幕吐槽已达今日上限（{}），丢弃", bot.getPetScreenDailyLimit());
            return;
        }
        if (!force && now - lastScreenAt.get() < bot.getPetScreenMinIntervalSeconds() * 1000L) {
            log.info("👀 距上次屏幕吐槽不足 {}s，丢弃（自动偷看节流）", bot.getPetScreenMinIntervalSeconds());
            return;
        }
        lastScreenAt.set(now);

        callExecutor(() -> processScreen(userId, imageBase64));
    }

    /** 单线程串行：视觉调用要数秒，排队比并发抢跑好 */
    private final java.util.concurrent.ExecutorService screenExecutor =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "pet-screen");
                t.setDaemon(true);
                return t;
            });

    private void callExecutor(Runnable task) {
        screenExecutor.submit(task);
    }

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        screenExecutor.shutdownNow();
    }

    private void processScreen(long userId, String imageBase64) {
        try {
            String dataUri = "data:image/jpeg;base64," + imageBase64;
            var reply = aiService.getVisionReply(userId, SCREEN_HINT, dataUri, false, 0L);
            String text = reply == null || reply.isBlank() ? "（屏幕花了吗，什么都没看见……）" : reply.text();
            String clean = tagParser.parse(text).displayText();
            pushService.onReply(userId, clean);
            log.info("👀 屏幕吐槽已发送 userId={}", userId);
        } catch (Exception e) {
            log.warn("👀 屏幕吐槽失败（不影响主流程）：{}", e.getMessage());
        }
    }
}
