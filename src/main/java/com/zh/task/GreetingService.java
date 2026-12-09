package com.zh.task;

import com.zh.client.QQMessageSender;
import com.zh.agent.service.AIService;
import com.zh.config.QQBotProperties;
import com.zh.service.FeedTargets;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 早晚问候的发送与去重。
 *
 * <p>用带过期时间的标记位记录已发送，是为了在进程重启或多实例下
 * 也只问候一次。
 */
@Slf4j
@Service
public class GreetingService {

    static final String SENT_KEY_PREFIX = "bot:state:greet:sent:";

    static final int SENT_KEY_TTL_HOURS = 26;

    private final QQMessageSender sender;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;
    private final com.zh.state.HistoryStore historyStore;
    private final AIService aiService;
    private final Random random = new Random();

    private static final int GREETING_JITTER_MINUTES = 60;

    private static final int GREETING_GRACE_MINUTES = 120;
    private static final String TARGET_KEY_PREFIX = "bot:state:greet:target:";
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");
    private static final DateTimeFormatter HHMM = DateTimeFormatter.ofPattern("HHmm");

    public GreetingService(QQMessageSender sender, StringRedisTemplate redis, QQBotProperties bot,
                           com.zh.state.HistoryStore historyStore, AIService aiService) {
        this.sender = sender;
        this.redis = redis;
        this.bot = bot;
        this.historyStore = historyStore;
        this.aiService = aiService;
    }

    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void tick() {
        if (!bot.isGreetingEnabled()) return;
        List<FeedTargets.FeedTarget> targets = FeedTargets.parse(bot.getGreetingTargets());
        if (targets.isEmpty()) return;
        List<GreetSlot> slots = parseSchedule(bot.getGreetingSchedule());
        if (slots.isEmpty()) return;

        LocalDateTime now = LocalDateTime.now();
        for (GreetSlot slot : slots) {
            LocalTime target = targetFor(now.toLocalDate(), slot);
            if (now.toLocalTime().isBefore(target)) {
                continue;
            }
            if (Duration.between(target, now.toLocalTime()).toMinutes() > GREETING_GRACE_MINUTES) {
                continue;
            }
            String sentKey = sentKey(now.toLocalDate(), slot);
            if (alreadySent(sentKey)) {
                continue;
            }
            announce(targets, slot, sentKey);
            return;
        }
    }

    private LocalTime targetFor(LocalDate date, GreetSlot slot) {
        String key = TARGET_KEY_PREFIX + date.format(DateTimeFormatter.BASIC_ISO_DATE)
                + ":" + slot.time().format(HHMM);
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null && !cached.isBlank()) {
                return LocalTime.parse(cached, HH_MM);
            }
        } catch (Exception ignored) {
        }
        LocalTime target = jittered(slot.time(),
                random.nextInt(GREETING_JITTER_MINUTES * 2 + 1) - GREETING_JITTER_MINUTES);
        try {
            redis.opsForValue().set(key, target.format(HH_MM), Duration.ofHours(26));
        } catch (Exception ignored) {
        }
        return target;
    }

    static LocalTime jittered(LocalTime anchor, int offsetMinutes) {
        LocalTime t = anchor.plusMinutes(offsetMinutes);
        if (anchor.getHour() >= 12 && t.isBefore(LocalTime.NOON)) {
            return LocalTime.of(23, 59);
        }
        if (t.isBefore(LocalTime.of(6, 0))) {
            return LocalTime.of(6, 0);
        }
        return t;
    }

    void announce(List<FeedTargets.FeedTarget> targets, GreetSlot slot, String sentKey) {
        if (sender.skipIfOffline("早晚问候")) return;
        boolean allOk = true;
        for (FeedTargets.FeedTarget t : targets) {

            String text = "group".equals(t.type()) ? slot.text() : generateGreeting(slot);
            boolean ok = "group".equals(t.type())
                    ? sender.sendGroup(t.id(), text)
                    : sender.sendPrivate(t.id(), text);
            if (!ok) {
                allOk = false;
                log.warn("问候投递失败: target={} slot={}", t, slot.time());
            } else {

                String key = "group".equals(t.type())
                        ? com.zh.state.HistoryStore.sessionKeyOf(0L, true, t.id())
                        : com.zh.state.HistoryStore.sessionKeyOf(t.id(), false, 0L);
                historyStore.appendAssistant(key,
                        "（我刚给" + ("group".equals(t.type()) ? "群里" : "主人") + "发了问候：" + text + "）");
            }
        }
        if (allOk) {
            markSent(sentKey);
            log.info("定时问候已推送: slot={} → {} 个目标", slot.time(), targets.size());
        }
    }

    private String generateGreeting(GreetSlot slot) {
        int hour = slot.time().getHour();
        String period = hour < 12 ? "早上" : (hour < 18 ? "下午" : "晚上");
        String kind = hour < 12 ? "早安，顺便催他起床/别赖床" : "晚安，顺便催他睡觉";
        String prompt = "（系统提示：现在是" + period + " " + slot.time()
                + "。用你自己的语气给主人发一句" + kind + "，10-30字，口语化、傲娇、嘴硬心软；"
                + "不要标签、不要解释、不要@人。）";
        try {
            String text = aiService.generateOffline(bot.getMasterQq(), prompt);
            if (text != null && !text.isBlank()) {
                text = text.replaceAll("\\s+", " ").trim();
                return text.length() > 60 ? text.substring(0, 60) : text;
            }
        } catch (Exception e) {
            log.warn("问候文案生成失败，回落固定文案: {}", e.getMessage());
        }
        return slot.text();
    }

    record GreetSlot(LocalTime time, String text) {
    }

    static List<GreetSlot> parseSchedule(String raw) {
        List<GreetSlot> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String piece : raw.trim().split("[|\\n]+")) {
            if (piece.isBlank()) continue;
            int eq = piece.indexOf('=');
            if (eq <= 0 || eq >= piece.length() - 1) continue;
            LocalTime time;
            try {
                time = LocalTime.parse(piece.substring(0, eq).trim(), DateTimeFormatter.ofPattern("HH:mm"));
            } catch (Exception e) {
                continue;
            }
            String text = piece.substring(eq + 1).trim();
            if (text.isEmpty()) continue;
            out.add(new GreetSlot(time, text));
        }
        return out;
    }

    static GreetSlot matchSlot(List<GreetSlot> slots, LocalTime now) {
        LocalTime minute = LocalTime.of(now.getHour(), now.getMinute());
        for (GreetSlot s : slots) {
            if (s.time().equals(minute)) return s;
        }
        return null;
    }

    static String sentKey(LocalDate date, GreetSlot slot) {
        return SENT_KEY_PREFIX + date.format(DateTimeFormatter.BASIC_ISO_DATE)
                + ":" + slot.time().format(DateTimeFormatter.ofPattern("HHmm"));
    }

    private boolean alreadySent(String key) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(key));
        } catch (Exception e) {
            log.warn("问候防重键读取失败，按未发处理: {}", e.getMessage());
            return false;
        }
    }

    private void markSent(String key) {
        try {
            redis.opsForValue().set(key, "1", java.time.Duration.ofHours(SENT_KEY_TTL_HOURS));
        } catch (Exception e) {
            log.warn("问候防重键写入失败（可能次日重复一次）: {}", e.getMessage());
        }
    }
}
