package com.zh.state.internal;

import com.zh.agent.component.AffectionPolicy;
import com.zh.agent.component.StateTranslator;
import com.zh.config.QQBotProperties;
import com.zh.entity.BotState;
import com.zh.state.StateManager;
import com.zh.state.StateSnapshot;
import com.zh.state.ThrottleStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

/**
 * 状态层实现（解耦方案 S1 由 agent/service/StateService 平移而来，逻辑零变化）：
 * Redis Hash 存储（bot:state:{userId}）。
 * <p>
 * 好感度 0-10000 万级刻度；规则 R1~R4 全部在 {@link AffectionPolicy} 纯函数内实现，
 * Redis 只做 CAS 乐观锁写入（rev 比对），不做规则判断。
 * <p>
 * Hash 字段（PLAN §1.4）：first_seen_at / days_known / affection / day_start_affection /
 * daily_delta / bonus_date / rev / mood_value / mood_today / last_active_date / last_topic
 * 另有独立 Key msg:count:{userId}:{yyyyMMdd}（当日消息数，疲劳度共用；S3 归 ThrottleStore）。
 * <p>
 * 降级（PLAN §1.10）：CAS 重试 3 次仍失败 → 放弃本次更新；读失败 → 按身份默认值，不阻塞 Prompt。
 */
@Slf4j
@Service
public class RedisStateManager implements StateManager {

    private static final String KEY_PREFIX = "bot:state:";
    private static final String F_FIRST_SEEN = "first_seen_at";
    private static final String F_DAYS_KNOWN = "days_known";
    private static final String F_AFFECTION = "affection";
    private static final String F_DAY_START = "day_start_affection";
    private static final String F_DAILY_DELTA = "daily_delta";
    private static final String F_BONUS_DATE = "bonus_date";
    private static final String F_REV = "rev";
    private static final String F_MOOD_VALUE = "mood_value";
    private static final String F_MOOD_TODAY = "mood_today";
    private static final String F_LAST_ACTIVE = "last_active_date";
    private static final String F_LAST_TOPIC = "last_topic";

    private static final DateTimeFormatter DF = DateTimeFormatter.ISO_LOCAL_DATE;
    private static final String DEFAULT_MOOD = "平静";
    private static final int CAS_MAX_RETRY = 3;
    private static final StateTranslator TRANSLATOR = new StateTranslator();

    private final StringRedisTemplate redis;
    private final QQBotProperties bot;
    private final AffectionPolicy policy;
    private final ThrottleStore throttleStore;
    private final com.zh.mapper.BotStateLogMapper stateLogMapper;
    /** 好感度流水异步落库线程池（bot-io-*，2026-11-05：不占 ForkJoinPool.commonPool） */
    private final java.util.concurrent.ExecutorService ioExecutor;

    /** bot_state_log 表可用性探测（缺表落缓存，流水静默停写，不影响好感度主流程） */
    private volatile Boolean stateLogReady;

    /**
     * 唯一构造器：Spring 注入 AffectionPolicy（它是无状态纯函数 bean，不要 new）。
     * 注意：多构造器会让 Spring 找不到可用构造器而报 "No default constructor found"。
     */
    public RedisStateManager(StringRedisTemplate redis, QQBotProperties bot, AffectionPolicy policy,
                             ThrottleStore throttleStore, com.zh.mapper.BotStateLogMapper stateLogMapper,
                             @org.springframework.beans.factory.annotation.Qualifier("ioExecutor") java.util.concurrent.ExecutorService ioExecutor) {
        this.redis = redis;
        this.bot = bot;
        this.policy = policy;
        this.throttleStore = throttleStore;
        this.stateLogMapper = stateLogMapper;
        this.ioExecutor = ioExecutor;
    }

    /**
     * 跨天检测（原子）：last_active_date != today 时一次性完成
     * days_known+1 / 心情值衰减 / 重置 day_start_affection / daily_delta / bonus_date / 心情词
     * 并发下只有一个请求真正跨天，其余全部跳过（PLAN §1.11-5）
     */
    private static final String LUA_CROSS_DAY = """
            local last = redis.call('HGET', KEYS[1], 'last_active_date')
            if last ~= ARGV[1] then
                local days = tonumber(redis.call('HGET', KEYS[1], 'days_known') or '0')
                redis.call('HSET', KEYS[1], 'days_known', days + 1)
                local mv = tonumber(redis.call('HGET', KEYS[1], 'mood_value') or '50')
                local decayed = mv - tonumber(ARGV[2])
                if decayed < 0 then decayed = 0 end
                redis.call('HSET', KEYS[1], 'mood_value', decayed)
                redis.call('HSET', KEYS[1], 'mood_today', ARGV[3])
                local aff = redis.call('HGET', KEYS[1], 'affection')
                if aff then
                    redis.call('HSET', KEYS[1], 'day_start_affection', aff)
                end
                redis.call('HSET', KEYS[1], 'daily_delta', '0')
                redis.call('HSET', KEYS[1], 'bonus_date', '')
                redis.call('HSET', KEYS[1], 'last_active_date', ARGV[1])
                return 1
            end
            return 0
            """;

    /**
     * CAS 写入：rev 一致才写入全部变更字段并 rev+1；不一致返回 -1（PLAN §1.5 ④）
     * <p>
     * <b>必须逐字段 HSET</b>：多字段 {@code HSET key f1 v1 f2 v2 ...} 是 Redis 4.0+ 语法，
     * 本机 Redis 3.2 执行会直接报 {@code ERR wrong number of arguments for 'hset' command}
     * （表现为 Spring 的 "Error in execution"）。
     */
    private static final String LUA_CAS_APPLY = """
            local rev = redis.call('HGET', KEYS[1], 'rev')
            if not rev then rev = '0' end
            if rev ~= ARGV[1] then return -1 end
            redis.call('HSET', KEYS[1], 'affection', ARGV[2])
            redis.call('HSET', KEYS[1], 'day_start_affection', ARGV[3])
            redis.call('HSET', KEYS[1], 'daily_delta', ARGV[4])
            redis.call('HSET', KEYS[1], 'bonus_date', ARGV[5])
            redis.call('HSET', KEYS[1], 'rev', ARGV[6])
            return tonumber(ARGV[6])
            """;

    private static final DefaultRedisScript<Long> SCRIPT_CROSS_DAY =
            new DefaultRedisScript<>(LUA_CROSS_DAY, Long.class);
    private static final DefaultRedisScript<Long> SCRIPT_CAS_APPLY =
            new DefaultRedisScript<>(LUA_CAS_APPLY, Long.class);

    /**
     * 读取状态（不存在则按身份初始化），含跨天逻辑；读路径唯一入口
     */
    @Override
    public BotState getState(long userId) {
        return getOrInitState(userId);
    }

    @Override
    public BotState getOrInitState(long userId) {
        String key = key(userId);
        String today = LocalDate.now().format(DF);

        // 1. 幂等初始化：按身份落死初始值（PLAN §1.4），无版本守卫（老数据靠部署时手工清 Redis）
        Boolean first = redis.opsForHash().putIfAbsent(key, F_FIRST_SEEN, today);
        if (Boolean.TRUE.equals(first)) {
            int init = initialAffection(userId);
            redis.opsForHash().putAll(key, Map.of(
                    F_DAYS_KNOWN, "1",
                    F_AFFECTION, String.valueOf(init),
                    F_DAY_START, String.valueOf(init),
                    F_DAILY_DELTA, "0",
                    F_BONUS_DATE, "",
                    F_REV, "0",
                    F_MOOD_VALUE, "50",
                    F_MOOD_TODAY, DEFAULT_MOOD,
                    F_LAST_ACTIVE, today));
            // 每用户只发生一次，但群聊首日可能一次性几十人触发 → 降 debug 防刷屏（2026-11-05）
            log.debug("🌱 用户 {} 状态档案初始化（好感度 {}，{}级）", userId, init, StateTranslator.levelOf(init));
        }

        // 2. 跨天检测（Lua 原子）：重置 R2/R3/R4 记账 + 心情衰减
        try {
            Long rolled = redis.execute(SCRIPT_CROSS_DAY, List.of(key), today,
                    String.valueOf(bot.getMoodDecayPerDay()), DEFAULT_MOOD);
            if (rolled != null && rolled == 1) {
                // 每用户每天一次，活跃群聊一天也会刷几十行 → 降 debug（2026-11-05）
                log.debug("🌅 用户 {} 跨天活跃：days_known +1，日常额度/越级锁/防刷标记已重置", userId);
            }
        } catch (Exception e) {
            log.warn("⚠️ 跨天检测失败（不影响本轮）: {} | Redis 根因: {}", e.getMessage(), rootMessage(e));
        }

        return readState(key, userId);
    }

    @Override
    public StateSnapshot snapshot(long userId) {
        BotState s = getOrInitState(userId);
        String topic;
        try {
            Object t = redis.opsForHash().get(key(userId), F_LAST_TOPIC);
            topic = t == null ? null : t.toString();
        } catch (Exception e) {
            topic = null;
        }
        return StateSnapshot.from(s, topic);
    }

    private int initialAffection(long userId) {
        return String.valueOf(userId).equals(String.valueOf(bot.getMasterQq()))
                ? bot.getInitialAffectionMaster()
                : bot.getInitialAffectionOther();
    }

    /**
     * 好感度日常通道统一入口（R1/R2 → R4 → CAS 写入）
     *
     * @return 写入后的好感度；CAS 3 次仍失败返回 -1（放弃本次更新，不影响回复）
     */
    @Override
    public int applyChange(long userId, AffectionPolicy.Kind kind, int delta) {
        return applyChange(userId, new AffectionPolicy.ChangeRequest(kind, delta));
    }

    @Override
    public int applyChange(long userId, AffectionPolicy.ChangeRequest req) {
        for (int i = 0; i < CAS_MAX_RETRY; i++) {
            try {
                // ① HGETALL（含 rev）
                Map<Object, Object> e = redis.opsForHash().entries(key(userId));
                if (e == null || e.isEmpty()) continue;

                // ② 跨天已在 getOrInitState 的 Lua 原子完成；此处直接按当前快照结算
                // ③ AffectionPolicy.decide 按 R1~R4 计算
                AffectionPolicy.Cfg cfg = policyCfg();
                String today = LocalDate.now().format(DF);
                AffectionPolicy.Decision d = policy.decide(
                        parseInt(e.get(F_AFFECTION), initialAffection(userId)),
                        parseInt(e.get(F_DAY_START), 0),
                        parseInt(e.get(F_DAILY_DELTA), 0),
                        str(e.get(F_BONUS_DATE), ""), today, req, cfg);
                if (d.rejected()) {
                    log.info("🚫 用户 {} 好感度变更被拒: {}", userId, d.reason());
                    return d.newAffection();
                }

                // ④ Lua CAS：比较 rev，一致则写入并 rev+1
                long nextRev = Long.parseLong(str(e.get(F_REV), "0")) + 1;
                Long r = redis.execute(SCRIPT_CAS_APPLY, List.of(key(userId)),
                        str(e.get(F_REV), "0"),
                        String.valueOf(d.newAffection()),
                        String.valueOf(parseInt(e.get(F_DAY_START), 0)),
                        String.valueOf(d.newDailyDelta()),
                        d.newBonusDate() == null ? "" : d.newBonusDate(),
                        String.valueOf(nextRev));
                if (r != null && r >= 0) {
                    // 每条消息都可能触发一次 CAS → 降 debug（WebUI 曲线仍照常落库）（2026-11-05）
                    log.debug("💗 用户 {} 好感度 {} -> {}（日常累计 {}，rev={}）",
                            userId, e.get(F_AFFECTION), d.newAffection(), d.newDailyDelta(), nextRev);
                    recordStateLog(userId, req.kind(), parseInt(e.get(F_AFFECTION), 0), d.newAffection());
                    return d.newAffection();
                }
                // ⑤ 返回 -1 → 重试（并发写冲突）
            } catch (Exception ex) {
                // Spring 的 RedisSystemException 外层只会说 "Error in execution"，
                // 真正的 `ERR ...` 在 cause 链最底部，必须打出来才有排查价值。
                log.warn("⚠️ 好感度 CAS 失败（第 {} 次）userId={}: {} | Redis 根因: {}",
                        i + 1, userId, ex.getMessage(), rootMessage(ex));
                log.debug("好感度 CAS 异常详情", ex);
            }
        }
        log.warn("⚠️ 好感度 CAS 重试 {} 次仍失败，放弃本次更新 userId={}", CAS_MAX_RETRY, userId);
        return -1;
    }

    /** 好感度流水异步落库（WebUI 曲线数据源）；缺表/失败静默跳过，绝不影响聊天主流程 */
    private void recordStateLog(long userId, AffectionPolicy.Kind kind, int oldAffection, int newAffection) {
        Boolean ready = stateLogReady;
        if (ready != null && !ready) return;
        java.util.concurrent.CompletableFuture.runAsync(() -> {
            try {
                com.zh.entity.BotStateLog row = new com.zh.entity.BotStateLog();
                row.setUserId(userId);
                row.setAffection(newAffection);
                row.setDelta(newAffection - oldAffection);
                row.setKind(kind == null ? "" : kind.name());
                row.setCreatedAt(LocalDateTime.now());
                stateLogMapper.insert(row);
                stateLogReady = true;
            } catch (Exception e) {
                if (isTableMissing(e)) {
                    stateLogReady = false;
                    log.warn("💗 bot_state_log 表不存在（未执行 sql/p11_state_log.sql），好感度流水停写，其余不受影响");
                } else {
                    log.debug("💗 好感度流水写入失败（忽略）: {}", e.getMessage());
                }
            }
        }, ioExecutor);
    }

    /** 沿 cause 链找 MySQL "doesn't exist"（错误码 1146） */
    private static boolean isTableMissing(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("doesn't exist")) return true;
        }
        return false;
    }

    /**
     * R3 极端通道入口：extreme 白名单外当作缺省退回日常（PLAN §1.10）。
     * ResponseParser 侧约定：extreme 非空时忽略同一次的 affection 字段。
     */
    @Override
    public int applyExtreme(long userId, String extreme) {
        AffectionPolicy.Kind kind;
        if ("praise".equalsIgnoreCase(extreme)) {
            kind = AffectionPolicy.Kind.EXTREME_PRAISE;
        } else if ("insult".equalsIgnoreCase(extreme)) {
            kind = AffectionPolicy.Kind.EXTREME_INSULT;
        } else {
            log.warn("🚫 extreme 值非法 [{}]，退回日常通道", extreme);
            return -1;
        }
        return applyChange(userId, new AffectionPolicy.ChangeRequest(kind, 0));
    }

    /**
     * AffectionPolicy.Cfg 从热更新配置实时构建
     */
    private AffectionPolicy.Cfg policyCfg() {
        return new AffectionPolicy.Cfg(
                bot.getAffectionStepLimit(),
                bot.getAffectionDailyNormalLimit(),
                bot.getAffectionExtremeBonusMin(),
                bot.getAffectionExtremeBonusMax(),
                bot.getAffectionExtremePenalty(),
                bot.getAffectionExtremeBonusDailyMax(),
                bot.getAffectionLevelJumpLimit());
    }

    /**
     * 覆盖今日心情（R3 之外的心情词更新走这里，不影响好感度）
     */
    @Override
    public void updateMood(long userId, String mood) {
        if (mood == null || mood.isBlank()) {
            return;
        }
        redis.opsForHash().put(key(userId), F_MOOD_TODAY, mood.trim());
    }

    /**
     * 更新最近话题（供下次"接上话茬"）
     */
    @Override
    public void updateLastTopic(long userId, String topic) {
        if (topic == null || topic.isBlank()) {
            return;
        }
        try {
            redis.opsForHash().put(key(userId), F_LAST_TOPIC, topic.trim());
        } catch (Exception e) {
            log.warn("⚠️ last_topic 写入失败: {}", e.getMessage());
        }
    }

    /**
     * 从 BOT_META 的 state_delta 一次性提取并更新状态（extreme 非空时忽略 affection）。
     * 任何一项失败只跳过该项，整体异常静默降级，绝不影响回复主流程。
     */
    @Override
    public void updateStateFromMeta(long userId, Map<String, Object> stateDelta) {
        if (stateDelta == null || stateDelta.isEmpty()) {
            return;
        }
        try {
            getOrInitState(userId); // 确保档案存在再写

            // 1. 极端通道优先：非空时忽略本次 affection（PLAN §1.6 互斥）
            String extreme = str(stateDelta.get("extreme"), "").trim();
            if (!extreme.isEmpty()) {
                int r = applyExtreme(userId, extreme);
                if (r >= 0 && !"praise".equalsIgnoreCase(extreme) && !"insult".equalsIgnoreCase(extreme)) {
                    log.warn("🚫 extreme [{}] 非白名单已拒绝", extreme);
                }
            } else {
                Object affection = stateDelta.containsKey("affection")
                        ? stateDelta.get("affection") : stateDelta.get("affectionToday");
                if (affection != null) {
                    int delta = parseIntValue(affection);
                    if (delta != 0) {
                        applyChange(userId, AffectionPolicy.Kind.NORMAL, delta);
                    }
                }
            }

            // 2. 今日心情
            Object mood = stateDelta.containsKey("mood_today")
                    ? stateDelta.get("mood_today") : stateDelta.get("moodToday");
            if (mood != null && !mood.toString().isBlank()) {
                updateMood(userId, mood.toString().trim());
            }

            // 3. 最近话题
            Object topic = stateDelta.containsKey("last_topic")
                    ? stateDelta.get("last_topic") : stateDelta.get("lastTopic");
            if (topic != null && !topic.toString().isBlank()) {
                updateLastTopic(userId, topic.toString().trim());
            }
        } catch (Exception e) {
            log.warn("⚠️ state_delta 应用失败（不影响回复）userId={}: {}", userId, e.getMessage());
        }
    }

    /**
     * 宽容解析数字：兼容 Integer/Long/Double/字符串（"3"、"+2"、"3.0"），非法返回 0
     */
    private int parseIntValue(Object v) {
        try {
            return (int) Math.round(Double.parseDouble(String.valueOf(v).trim()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * 疲劳度纯算式入口（PLAN §1.4：算出来直接用，不存储）。
     * Redis 异常或疲劳开关关闭返回 -1（Prompt 侧跳过疲劳行）。
     */
    @Override
    public int computeFatigue(long userId, LocalDateTime now) {
        if (!bot.isFatigueEnabled()) {
            return -1;
        }
        try {
            // S3 起 msg:count 归 ThrottleStore 所有，此处只读（原直读 Redis 改为委托，行为不变）
            int msgCount = throttleStore.messageCountToday(userId);

            // 空闲时长：last_active_date 只到天，用当天是否已活跃粗略判定（≥2h 精度以 last 活跃日为准的简化版）
            Object last = redis.opsForHash().get(key(userId), F_LAST_ACTIVE);
            long idleHours = 0;
            if (last != null && !now.format(DF).equals(last.toString())) {
                idleHours = 2; // 上次活跃不在今天，视为已空闲足够久
            }
            return StateTranslator.computeFatigue(now.getHour(), msgCount, idleHours);
        } catch (Exception e) {
            log.warn("⚠️ 疲劳度计算失败（跳过）: {}", e.getMessage());
            return -1;
        }
    }

    /**
     * 距上次活跃的间隔天数（只读，不触发跨天刷新）。
     * 必须在 getOrInitState 之前调用——跨天检测会把 last_active_date 刷成今天。
     */
    @Override
    public long daysSinceLastActive(long userId) {
        try {
            Object last = redis.opsForHash().get(key(userId), F_LAST_ACTIVE);
            LocalDate lastDate = parseDate(last);
            if (lastDate == null) {
                return 0;
            }
            return Math.max(0, ChronoUnit.DAYS.between(lastDate, LocalDate.now()));
        } catch (Exception e) {
            log.warn("⚠️ 读取活跃间隔失败: {}", e.getMessage());
            return 0;
        }
    }

    @Override
    public boolean bonusUsedToday(long userId) {
        try {
            Object b = redis.opsForHash().get(key(userId), F_BONUS_DATE);
            return b != null && !b.toString().isBlank()
                    && b.toString().equals(LocalDate.now().toString());
        } catch (Exception e) {
            log.debug("bonus_date 读取失败，按未占用处理: {}", e.getMessage());
            return false;
        }
    }

    /**
     * 生成给大模型的状态提示词（内部自读状态 + 疲劳计算；全程 try/catch 降级）
     */
    @Override
    public String getStatePrompt(long userId) {
        return getStatePrompt(getState(userId), userId);
    }

    /**
     * 重载：PromptAssembler 已持有状态时直接传入，避免重复读 Redis
     */
    @Override
    public String getStatePrompt(BotState s, long userId) {
        try {
            int fatigue = computeFatigue(userId, LocalDateTime.now());
            return TRANSLATOR.translate(s, fatigue);
        } catch (Exception e) {
            log.warn("⚠️ 状态提示词生成失败: {}", e.getMessage());
            return "";
        }
    }

    /* ---------- 私有工具 ---------- */

    private String key(long userId) {
        return KEY_PREFIX + userId;
    }

    private BotState readState(String key, long userId) {
        try {
            Map<Object, Object> e = redis.opsForHash().entries(key);
            int init = initialAffection(userId);
            return BotState.builder()
                    .firstSeenAt(parseDate(e.get(F_FIRST_SEEN)))
                    .daysKnown(parseInt(e.get(F_DAYS_KNOWN), 1))
                    .affection(parseInt(e.get(F_AFFECTION), init))
                    .dayStartAffection(parseInt(e.get(F_DAY_START), init))
                    .dailyDelta(parseInt(e.get(F_DAILY_DELTA), 0))
                    .bonusDate(str(e.get(F_BONUS_DATE), ""))
                    .rev(Long.parseLong(str(e.get(F_REV), "0")))
                    .moodValue(parseInt(e.get(F_MOOD_VALUE), 50))
                    .moodToday(str(e.get(F_MOOD_TODAY), DEFAULT_MOOD))
                    .lastActiveDate(parseDate(e.get(F_LAST_ACTIVE)))
                    .build();
        } catch (Exception e) {
            // 读失败 → 按身份默认值，不阻塞 Prompt 组装（PLAN §1.10）
            log.warn("⚠️ 状态读取失败，返回默认状态 userId={}: {}", userId, e.getMessage());
            int init = initialAffection(userId);
            return BotState.builder()
                    .daysKnown(1)
                    .affection(init)
                    .dayStartAffection(init)
                    .dailyDelta(0)
                    .bonusDate("")
                    .rev(0)
                    .moodValue(50)
                    .moodToday(DEFAULT_MOOD)
                    .lastActiveDate(LocalDate.now())
                    .build();
        }
    }

    private LocalDate parseDate(Object v) {
        try {
            return v == null ? null : LocalDate.parse(v.toString(), DF);
        } catch (Exception ex) {
            return null;
        }
    }

    private int parseInt(Object v, int def) {
        try {
            return v == null ? def : Integer.parseInt(v.toString().trim());
        } catch (NumberFormatException ex) {
            return def;
        }
    }

    private String str(Object v, String def) {
        return v == null ? def : v.toString();
    }

    /**
     * 取异常链最底层的 message。
     * Spring 的 {@code RedisSystemException} 外层只有 "Error in execution"，
     * 真正的 {@code ERR wrong number of arguments ...} 在 cause 里，不看根因等于没日志。
     */
    private static String rootMessage(Throwable ex) {
        Throwable cur = ex;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage();
    }
}
