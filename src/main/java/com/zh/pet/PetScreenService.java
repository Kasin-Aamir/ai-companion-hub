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
 * 屏幕观察的限频与解读。
 *
 * <p>用时间戳限频，是为了防止用户反复触发导致连续调用模型；
 * 提示词强调「说具体内容」，避免模型泛泛而谈。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PetScreenService {

    static final String SCREEN_HINT =
            "（系统提示：主人主动让你看了他现在的电脑屏幕截图。请根据截图里能看到的具体内容"
                    + "（在做什么/看的什么/玩的什么/写的什么代码）自然地吐槽或点评一句，要具体、口语化、简短，可以傲娇）";

    private final QQBotProperties bot;
    private final com.zh.agent.service.AIService aiService;
    private final PetPushService pushService;
    private final ReplyTagParser tagParser = new ReplyTagParser();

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
            log.info("屏幕吐槽已达今日上限（{}），丢弃", bot.getPetScreenDailyLimit());
            return;
        }
        if (!force && now - lastScreenAt.get() < bot.getPetScreenMinIntervalSeconds() * 1000L) {
            log.info("距上次屏幕吐槽不足 {}s，丢弃（自动偷看节流）", bot.getPetScreenMinIntervalSeconds());
            return;
        }
        lastScreenAt.set(now);

        callExecutor(() -> processScreen(userId, imageBase64));
    }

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
            log.info("屏幕吐槽已发送 userId={}", userId);
        } catch (Exception e) {
            log.warn("屏幕吐槽失败（不影响主流程）：{}", e.getMessage());
        }
    }
}
