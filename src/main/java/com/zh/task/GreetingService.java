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
 * 定时晨昏问候（B6，2026-11-07）：每天在配置的时刻（如 09:00 早安 / 23:00 晚安）向
 * bot-config.json 配置的群/好友推送一句问候文案。实现复用 B1 {@link BlogFeedService} 的模式。
 *
 * 设计要点：
 * - 时刻+文案单键可配：greetingSchedule = "HH:mm=文案[|HH:mm=文案]"（段间 | 分隔），多档任意；
 * - 防重：Redis {@link #SENT_KEY_PREFIX}{yyyyMMdd}:{HHmm} 记当天该档已发（bot:state: 前缀，
 *   部署清 Redis 后自动重置；键带日期过期自动消失，设 26h 寿命兜底跨午夜）；
 * - 投递失败不写防重键 → 下一 tick（同分钟内）自动重试，分钟过去自然放弃；
 * - 降级死命令：开关关 / 未配目标 / 未配 schedule / 该档文案空 → 永不推送（铁律①②④）；
 * - tick 每 60s 醒一次自查到点，schedule 改配置热生效不用重启。
 * 默认关（防打扰），由主人在后台按需开启。
 */
@Slf4j
@Service
public class GreetingService {

    /** 防重键前缀：+ yyyyMMdd:HHmm（bot:state: 前缀，部署前清 bot:state:* 会一并重置） */
    static final String SENT_KEY_PREFIX = "bot:state:greet:sent:";
    /** 防重键寿命（小时）：跨过午夜再留 2h 余量，过期自动清 */
    static final int SENT_KEY_TTL_HOURS = 26;

    private final QQMessageSender sender;
    private final StringRedisTemplate redis;
    private final QQBotProperties bot;
    private final com.zh.state.HistoryStore historyStore;
    private final AIService aiService;
    private final Random random = new Random();

    /** 每天在锚点（如 09:00 / 23:00）附近随机偏移的上限（分钟） */
    private static final int GREETING_JITTER_MINUTES = 60;
    /** 到点后多久内仍可补发（机器人重启/短暂离线）；超过就当日放弃，不半夜补早安 */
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

    /** 每 60s 醒一次，自查是否到点（schedule 可配热生效，不用重启） */
    @Scheduled(fixedDelay = 60_000, initialDelay = 90_000)
    public void tick() {
        if (!bot.isGreetingEnabled()) return;
        List<FeedTargets.FeedTarget> targets = FeedTargets.parse(bot.getGreetingTargets());
        if (targets.isEmpty()) return; // 死命令：没配目标 = 永不推送
        List<GreetSlot> slots = parseSchedule(bot.getGreetingSchedule());
        if (slots.isEmpty()) return; // 死命令：没配时刻文案 = 永不推送

        LocalDateTime now = LocalDateTime.now();
        for (GreetSlot slot : slots) {
            LocalTime target = targetFor(now.toLocalDate(), slot);
            if (now.toLocalTime().isBefore(target)) {
                continue;
            }
            if (Duration.between(target, now.toLocalTime()).toMinutes() > GREETING_GRACE_MINUTES) {
                continue; // 当日已过窗口（比如中午才启动），不补早安
            }
            String sentKey = sentKey(now.toLocalDate(), slot);
            if (alreadySent(sentKey)) {
                continue;
            }
            announce(targets, slot, sentKey);
            return;
        }
    }

    /** 当天该档的随机目标时刻：首次访问时掷一次并缓存（重启后不重掷），跨天重新随机 */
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

    /** 锚点 + 偏移；晚间档不跨天（最多 23:59），凌晨下限 06:00 */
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

    /** 推送一档问候；全部目标投递成功才写防重键（有失败 → 同分钟下轮重试） */
    void announce(List<FeedTargets.FeedTarget> targets, GreetSlot slot, String sentKey) {
        if (sender.skipIfOffline("早晚问候")) return; // 掉线整轮跳过，防重键不写、恢复后自然补发
        boolean allOk = true;
        for (FeedTargets.FeedTarget t : targets) {
            // 2026-11-16：私聊问候改成按人设现生成（固定文案与幽幽性格脱节）；群聊/生成失败回落配置文案
            String text = "group".equals(t.type()) ? slot.text() : generateGreeting(slot);
            boolean ok = "group".equals(t.type())
                    ? sender.sendGroup(t.id(), text)
                    : sender.sendPrivate(t.id(), text);
            if (!ok) {
                allOk = false;
                log.warn("🌅 问候投递失败: target={} slot={}", t, slot.time());
            } else {
                // 她自己发的问候也要进上下文，否则下轮聊天她不知道自己说过
                String key = "group".equals(t.type())
                        ? com.zh.state.HistoryStore.sessionKeyOf(0L, true, t.id())
                        : com.zh.state.HistoryStore.sessionKeyOf(t.id(), false, 0L);
                historyStore.appendAssistant(key,
                        "（我刚给" + ("group".equals(t.type()) ? "群里" : "主人") + "发了问候：" + text + "）");
            }
        }
        if (allOk) {
            markSent(sentKey);
            log.info("🌅 定时问候已推送: slot={} → {} 个目标", slot.time(), targets.size());
        }
    }

    /** 按人设现生成一句私聊问候；失败回落 config 里的固定文案（永远不让定时任务因模型故障静默） */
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
            log.warn("🌅 问候文案生成失败，回落固定文案: {}", e.getMessage());
        }
        return slot.text();
    }

    // ===== 纯函数（铁律⑤，单测覆盖） =====

    /** 单档问候：时刻 + 文案 */
    record GreetSlot(LocalTime time, String text) {
    }

    /**
     * 解析 greetingSchedule："09:00=早安|23:00=晚安"（段间 |／换行分隔，段内 = 分时刻与文案）。
     * 时刻非法（非 HH:mm）或文案空白的段忽略；全非法 → 空列表 = 功能不生效。
     */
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

    /** 到点匹配：当前 HH:mm 与某档相等（分钟精度）→ 返回该档，否则 null */
    static GreetSlot matchSlot(List<GreetSlot> slots, LocalTime now) {
        LocalTime minute = LocalTime.of(now.getHour(), now.getMinute());
        for (GreetSlot s : slots) {
            if (s.time().equals(minute)) return s;
        }
        return null;
    }

    /** 防重键：bot:state:greet:sent:{yyyyMMdd}:{HHmm}（当天当档唯一） */
    static String sentKey(LocalDate date, GreetSlot slot) {
        return SENT_KEY_PREFIX + date.format(DateTimeFormatter.BASIC_ISO_DATE)
                + ":" + slot.time().format(DateTimeFormatter.ofPattern("HHmm"));
    }

    // ===== Redis 读写 =====

    private boolean alreadySent(String key) {
        try {
            return Boolean.TRUE.equals(redis.hasKey(key));
        } catch (Exception e) {
            log.warn("🌅 问候防重键读取失败，按未发处理: {}", e.getMessage());
            return false;
        }
    }

    private void markSent(String key) {
        try {
            redis.opsForValue().set(key, "1", java.time.Duration.ofHours(SENT_KEY_TTL_HOURS));
        } catch (Exception e) {
            log.warn("🌅 问候防重键写入失败（可能次日重复一次）: {}", e.getMessage());
        }
    }
}
