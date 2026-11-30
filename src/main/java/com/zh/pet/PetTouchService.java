package com.zh.pet;

import com.zh.agent.service.AIService;
import com.zh.config.QQBotProperties;
import com.zh.handler.ReplyTagParser;
import com.zh.tts.TtsParam;
import com.zh.tts.TtsService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 桌宠分区触摸（PLAN §11.9，连击版）：
 * <p>
 * 桌宠 touch 消息不再发 QQ 私聊，改为桌宠本地互动：
 * <ul>
 *   <li>连击模式：点击只累加连击并重置结束定时器，<b>连击停下（petTouchComboEndMs 内无新点击）
 *   才回复一次</b>——连击次数、连击时长、今日累计一起拼进提示词，让幽幽自己区分
 *   单次轻摸和连戳十几下的反应；</li>
 *   <li>回复走 AI（scene=TOUCH，好感度/记忆照常结算）→ 清洗标签 → 推 reply 气泡 →
 *   TTS 合成 → 推 call_voice 语音（口型联动）；不发 QQ 消息。</li>
 * </ul>
 * 降级：LLM/TTS 失败只推兜底文案，全程吞异常不影响聊天主流程。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PetTouchService {

    /** 分区触摸基础提示词（与 MessageHandler.TOUCH_PROMPTS 保持同款语气） */
    private static final Map<String, String> TOUCH_PROMPTS = Map.of(
            "head_pat", "（系统提示：主人温柔地摸了摸你的头",
            "tickle", "（系统提示：主人戳了戳你的肚子挠你痒痒",
            "leg_poke", "（系统提示：主人戳了戳你的小腿");

    private static final String DEFAULT_PROMPT = "（系统提示：对方戳了戳你的头像";
    private static final String FALLBACK_REPLY = "（幽幽被戳得晕乎乎的……）";

    private final AIService aiService;
    private final TtsService ttsService;
    private final PetPushService pushService;
    private final QQBotProperties bot;
    private final ReplyTagParser tagParser = new ReplyTagParser();

    /** 用户×部位 → 连击状态 */
    private final ConcurrentHashMap<String, Combo> combos = new ConcurrentHashMap<>();

    /** 用户×部位 → [日期epochDay, 今日累计]：与连击状态分离，跨连击保留、跨天重置 */
    private final ConcurrentHashMap<String, long[]> dailyCounters = new ConcurrentHashMap<>();

    /** 连击结束判定定时器：每次点击重置，到点无新点击即回复 */
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(1, r -> {
        Thread t = new Thread(r, "pet-touch");
        t.setDaemon(true);
        return t;
    });

    @jakarta.annotation.PreDestroy
    public void shutdown() {
        scheduler.shutdownNow();
    }

    /** 连击期间桌宠的本地反馈（不回复） */
    public void touch(long userId, String zone) {
        if (userId == bot.getBlockedQq()) return;
        String key = userId + ":" + (zone == null ? "" : zone);
        long now = System.currentTimeMillis();
        long today = bumpDaily(key, now);
        Combo combo = combos.compute(key, (k, old) -> {
            Combo c = (old == null || old.expired(now)) ? new Combo(now) : old;
            c.record(now);
            return c;
        });
        combo.dailyCount = (int) today;
        // 重置结束定时器：到点仍无新点击 → 连击结束，回复
        AtomicReference<ScheduledFuture<?>> ref = combo.timer;
        ScheduledFuture<?> oldTimer = ref.getAndSet(scheduler.schedule(
                () -> finishCombo(userId, key, combo),
                Math.max(200, bot.getPetTouchComboEndMs()), TimeUnit.MILLISECONDS));
        if (oldTimer != null) {
            oldTimer.cancel(false);
        }
        log.debug("🐾 触摸连击 key={} 第 {} 次", key, combo.count);
    }

    /** 连击结束 → 差异化回复（次数/时长/今日累计拼进提示词） */
    private void finishCombo(long userId, String key, Combo combo) {
        combos.remove(key);
        int count = combo.count;
        int seconds = (int) Math.max(1, (combo.lastAt - combo.firstAt + 1) / 1000);
        int today = combo.dailyCount;
        String zone = key.substring(key.indexOf(':') + 1);
        String base = TOUCH_PROMPTS.getOrDefault(zone, DEFAULT_PROMPT);
        StringBuilder prompt = new StringBuilder(base).append("，请针对这个动作给出反应）");
        prompt.append("【互动数据：");
        if (count == 1) {
            prompt.append("这是单独的一次触摸");
        } else {
            prompt.append("主人刚刚").append(seconds).append("秒内连续触摸了 ").append(count).append(" 次（连击）");
        }
        prompt.append("，这是今天第 ").append(today).append(" 次");
        prompt.append("。请结合连击情况自然反应：单次轻触和连戳很多次的反应应当明显不同】");
        log.info("🐾 触摸连击结束 userId={} zone={} 次数={} 时长={}s 今日={} -> 回复", userId, zone, count, seconds, today);
        try {
            com.zh.agent.component.ReplyResult reply = aiService.getAIReply(userId, prompt.toString(), false, 0L, "TOUCH");
            String text = (reply == null || reply.isBlank()) ? FALLBACK_REPLY : reply.text();
            ReplyTagParser.ReplyTags tags = tagParser.parse(text);
            String clean = tags.displayText();
            // 先合成后推送：文字与语音几乎同时到，气泡出现即开口（与通话链路同款关键同步）
            String path = ttsService.synthesize(clean, TtsParam.EMPTY, tags.emotion());
            pushService.onReply(userId, clean);
            if (path != null) {
                pushService.callVoice(path, tags.emotion());
            } else {
                log.warn("🐾 触摸语音合成失败，本轮只发文字");
            }
        } catch (Exception e) {
            log.warn("🐾 触摸回复失败：{}", e.getMessage());
            try {
                pushService.onReply(userId, FALLBACK_REPLY);
            } catch (Exception e2) {
                log.warn("🐾 兜底回复推送也失败（桌宠可能未连接）: {}", e2.getMessage());
            }
        }
    }

    /** 今日累计 +1（跨天按日期 key 重置），返回累计后的今日次数 */
    private long bumpDaily(String key, long now) {
        long today = now / 86_400_000L; // epochDay，跨天自然换 key
        // 过期清扫（2026-11-05）：跨天后旧日期条目不再有用，攒多了顺手清掉防无限增长
        if (dailyCounters.size() > 256) {
            dailyCounters.values().removeIf(c -> c[0] != today);
        }
        long[] c = dailyCounters.compute(key, (k, old) ->
                (old == null || old[0] != today) ? new long[]{today, 1} : new long[]{old[0], old[1] + 1});
        return c[1];
    }

    /** 连击状态：起止时间与次数（今日累计在 dailyCounters，跨连击保留） */
    private static final class Combo {
        final long firstAt;
        volatile long lastAt;
        volatile int count;
        volatile int dailyCount;
        final AtomicReference<ScheduledFuture<?>> timer = new AtomicReference<>();

        Combo(long now) {
            this.firstAt = now;
            this.lastAt = now;
            this.count = 0;
            this.dailyCount = 0;
        }

        boolean expired(long now) {
            // 连击早已自然结束（>10s 无点击视为新一轮；正常结束由定时器 remove 兜底）
            return now - lastAt > 10_000;
        }

        void record(long now) {
            lastAt = now;
            count++;
        }
    }
}
