package com.zh.agent.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.zh.config.QQBotProperties;
import com.zh.entity.MemoryItem;
import com.zh.entity.BotMemory;
import com.zh.mapper.BotMemoryMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 长期记忆层：写入（带防线）+ 检索（LIKE 命中 + 综合分排序）
 * <p>
 * P2 树状长期记忆（PLAN §2）：记忆"用进废退"——
 * <ul>
 *   <li>排序改为综合分 {@code weight + importance*5 - 闲置天数*2}（公式见 {@link com.zh.agent.component.MemoryScore}）；</li>
 *   <li>仅在关键词命中路径触发召回强化（异步 +N 并刷新 last_access_time）；无命中回退分支绝不强化，防全库通胀；</li>
 *   <li>未执行 P2 DDL 时（weight 列缺失）自动探测并退回旧版 importance+created_at 排序，功能不炸（PLAN §2.6）。</li>
 * </ul>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private final BotMemoryMapper memoryMapper;
    private final QQBotProperties bot;

    /** 召回强化异步线程池（bot-io-*，2026-11-05：不占 ForkJoinPool.commonPool）；@Resource 按名注入避开双 ExecutorService 歧义 */
    @jakarta.annotation.Resource(name = "ioExecutor")
    private java.util.concurrent.ExecutorService ioExecutor;

    private static final int TOP_N = 5;                // 检索条数
    private static final int CONTENT_MAX_LEN = 500;    // content 截断
    private static final int MAX_TAGS = 3;             // 最多 3 个标签
    private static final int TAGS_MAX_LEN = 200;       // tags 总长截断（列宽 255）
    private static final int MAX_KEYWORDS = 8;         // 单次检索最多关键词数
    private static final long CAPACITY_PER_USER = 1000;// 单用户软容量上限

    /**
     * 综合分排序表达式（PLAN §2.3 定稿）：单用户未归档 ≤1000 行，MySQL filesort 可接受，不加函数索引。
     * 公式语义与 MemoryScore.of 镜像，由 MemoryScoreTest 锁定。
     */
    private static final String SCORE_ORDER_LIMIT =
            "ORDER BY (weight + importance * 5 - DATEDIFF(NOW(), COALESCE(last_access_time, created_at)) * 2) DESC LIMIT ";

    private static final Set<String> VALID_TYPES = Set.of(
            BotMemory.TYPE_EVENT, BotMemory.TYPE_FACT_USER,
            BotMemory.TYPE_PROMISE, BotMemory.TYPE_SELF_FLAG);

    /** weight 列可用性探测缓存：null=未探测；探测到 Unknown column 才落 false（连接抖动不落缓存） */
    private volatile Boolean weightReady;

    /* ==================== 写入 ==================== */

    /**
     * 保存一条模型提取的记忆。
     * 内置防线：类型白名单 / 内容截断 / 标签规整 / 精确去重 / 软容量保护
     *
     * @return true=已写入 false=被跳过（非法或重复）
     */
    public boolean saveMemory(long userId, MemoryItem item) {
        if (item == null || item.getContent() == null || item.getContent().isBlank()) {
            return false;
        }
        String type = normalizeType(item.getType());
        if (type == null) {
            log.warn("⚠️ 非法记忆类型 [{}]，跳过: {}", item.getType(), item.getContent());
            return false;
        }
        String content = item.getContent().trim().replaceAll("\\s+", " ");
        if (content.length() > CONTENT_MAX_LEN) {
            content = content.substring(0, CONTENT_MAX_LEN);
        }
        String tags = normalizeTags(item.getTags());

        // 去重（2026-12-02 幂等改造）：原子 INSERT...WHERE NOT EXISTS，见 BotMemoryMapper.insertIfAbsent。
        // 旧实现 selectCount + insert 两步非原子，重复消息并发进 4 线程池时会双双入库。
        BotMemory m = new BotMemory();
        m.setUserId(userId);
        m.setMemType(type);
        m.setContent(content);
        m.setTags(tags);
        m.setImportance(clampImportance(item.getImportance()));
        m.setCreatedAt(LocalDateTime.now());
        m.setArchived(BotMemory.NOT_ARCHIVED);
        // P2：新记忆写入初始权重（memoryWeightInit）。DDL 未就绪时不设置——INSERT 默认 NOT_NULL 策略，
        // weight 为 null 时该列不进 SQL，插入不受影响（PLAN §2.6）
        if (weightColumnReady()) {
            m.setWeight(Math.max(0, bot.getMemoryWeightInit()));
        }
        int inserted = memoryMapper.insertIfAbsent(m);
        if (inserted == 0) {
            log.info("🔁 重复记忆，跳过: {}", content);
            return false;
        }

        enforceCapacity(userId);
        // 新记忆写入后立即失效检索缓存，否则下一轮 Prompt 还是旧的那 5 条
        promptCache.remove(userId);
        return true;
    }

    /** 批量保存（阶段四解析出 remember 数组后整组传入），返回实际写入条数 */
    public int saveMemories(long userId, List<MemoryItem> items) {
        if (items == null || items.isEmpty()) return 0;
        int saved = 0;
        for (MemoryItem item : items) {
            if (saveMemory(userId, item)) saved++;
        }
        return saved;
    }

    /**
     * 按 Prompt 里的记忆编号作废旧记忆（2026-12-07，BOT_META.supersede）。
     * <p>
     * 软删语义：archived=1，不物理删除，痕迹留在表里（与容量挤出、衰减归零共用同一标记，
     * 因此后台无法区分"被取代"和"被挤出"——需要区分时再加 archive_reason 列）。
     * 越界 / 重复序号一律忽略；ids 为空（本轮没检索记忆或缓存已失效）时直接返回 0。
     *
     * @param ordinals META 里的 1-based 序号
     * @param ids      {@link #recentMemoryIds(long)} 给出的本轮编号映射
     * @return 实际归档条数
     */
    public int archiveByOrdinals(long userId, List<Integer> ordinals, List<Long> ids) {
        List<Long> target = com.zh.agent.component.MemorySupersede.resolve(ordinals, ids);
        if (target.isEmpty()) return 0;
        int archived = memoryMapper.archiveSuperseded(userId, target);
        if (archived > 0) {
            promptCache.remove(userId); // 下一轮 Prompt 必须立刻看到归档结果
            log.info("🗑️ supersede 归档 {} 条旧记忆 userId={} ordinals={}", archived, userId, ordinals);
        }
        return archived;
    }

    /* ==================== 检索 ==================== */

    /**
     * 按最近输入检索：关键词 LIKE 命中 content/tags → 综合分排序取前 5 条未归档；
     * 无命中时回退为"最近的重要记忆"（同样按综合分排序），保证 Prompt 不至于空转。
     * <p>
     * P2（PLAN §2.3）：<b>仅在关键词命中路径</b>触发召回强化（异步 +memoryBoost 并刷新 last_access_time）；
     * 无命中回退分支绝不强化，否则全库通胀、权重失去区分度。
     */
    public List<BotMemory> retrieveMemories(long userId, String recentInput) {
        List<String> keywords = extractKeywords(recentInput);
        if (!keywords.isEmpty()) {
            List<BotMemory> hit = selectTop(userId, true, keywords);
            if (!hit.isEmpty()) {
                // 关键词命中路径：召回强化（异步，失败只记 warn，不影响本轮回复）
                boostMemories(hit.stream().map(BotMemory::getId).filter(Objects::nonNull).toList());
                return hit;
            }
        }
        return selectTop(userId, false, null);
    }

    /** 拼接为 Prompt 片段；无记忆返回空串（调用方可整段省略） */
    public String retrieveMemoriesPrompt(long userId, String recentInput) {
        // 2026-12-02 性能修复：这是每条消息里最贵的一次 DB 操作
        //（最多 8 个关键词 × content/tags = 16 个 LIKE '%x%' OR，索引全废 + ORDER BY 里算 DATEDIFF 必 filesort）。
        // 同一用户 60s 内复用上一次结果；saveMemory / decayMemories / archiveByOrdinals 会主动失效。
        long now = System.currentTimeMillis();
        CachedPrompt cached = promptCache.get(userId);
        if (cached != null && now - cached.at() < PROMPT_CACHE_TTL_MS) {
            return cached.prompt();
        }
        BuiltPrompt built = buildMemoriesPrompt(userId, recentInput);
        if (promptCache.size() > PROMPT_CACHE_MAX) {
            promptCache.clear(); // 按用户增长的小 Map 软上限，丢的只是缓存
        }
        promptCache.put(userId, new CachedPrompt(built.prompt(), built.ids(), now));
        return built.prompt();
    }

    /**
     * 本轮 Prompt 里【历史记忆】的编号 → 记忆 id 映射（1-based 序号对应列表下标）。
     * 供 {@code ResponseParser} 解析 META 的 supersede 序号用。
     * 缓存失效或本轮没检索记忆（如主动消息走 lite prompt）时返回空列表，supersede 自然失效。
     */
    public List<Long> recentMemoryIds(long userId) {
        CachedPrompt c = promptCache.get(userId);
        return c == null ? List.of() : c.ids();
    }

    /** 检索缓存条目（60s TTL）；ids 与 prompt 里的编号严格同序 */
    private record CachedPrompt(String prompt, List<Long> ids, long at) {
    }

    /** 检索 + 拼装结果；ids 下标 i 对应 Prompt 里第 i+1 条 */
    private record BuiltPrompt(String prompt, List<Long> ids) {
    }

    private static final long PROMPT_CACHE_TTL_MS = 60_000;
    private static final int PROMPT_CACHE_MAX = 2_000;
    private final java.util.Map<Long, CachedPrompt> promptCache = new java.util.concurrent.ConcurrentHashMap<>();

    /** 真正的检索 + 拼装（原 retrieveMemoriesPrompt 实现） */
    private BuiltPrompt buildMemoriesPrompt(long userId, String recentInput) {
        List<BotMemory> list = retrieveMemories(userId, recentInput);
        if (list.isEmpty()) return new BuiltPrompt("", List.of());
        StringBuilder sb = new StringBuilder("【历史记忆】以下是你们过去的重要记忆，可自然引用，不要逐条复读；\n"
                + "已经反复提过的事不要再主动提起（尤其是旧承诺、旧抱怨），除非对方先提到；同一条记忆不要连续多轮引用。\n");
        // ids 必须与编号严格同序：下标 i 对应第 i+1 条，供 supersede 定位（2026-12-07）。
        // 这里绝不能用 stream().filter(非空) —— 会打乱下标，导致作废错条。
        List<Long> ids = new ArrayList<>(list.size());
        int i = 1;
        for (BotMemory m : list) {
            String content = m.getContent() == null ? "" : m.getContent();
            // 2026-11-16 压降：单条记忆最多 80 字（原来整条塞进 prompt，长记忆很吃 token）
            if (content.length() > 80) {
                content = content.substring(0, 80) + "…";
            }
            sb.append(i++).append(". [").append(typeLabel(m.getMemType())).append("]")
              .append(content);
            if (m.getTags() != null && !m.getTags().isBlank()) {
                sb.append("（标签：").append(m.getTags()).append("）");
            }
            sb.append('\n');
            ids.add(m.getId());
        }
        return new BuiltPrompt(sb.toString(), ids);
    }

    /* ==================== 用进废退（P2，PLAN §2.2）==================== */

    /**
     * 关键词召回强化：一条批量 UPDATE（LEAST 封顶 memoryWeightMax + 刷新 last_access_time），异步执行。
     * 强化失败只记 warn，本轮回复不受影响（PLAN §2.6）。
     */
    public void boostMemories(List<Long> ids) {
        if (ids == null || ids.isEmpty() || !weightColumnReady()) {
            return;
        }
        int boost = Math.max(0, bot.getMemoryBoost());
        int max = Math.max(1, bot.getMemoryWeightMax());
        Runnable task = () -> {
            try {
                int n = memoryMapper.boostWeights(ids, boost, max);
                log.info("🧠 召回强化：{} 条记忆权重 +{}（封顶 {}）并刷新访问时间", n, boost, max);
            } catch (Exception e) {
                log.warn("🧠 记忆强化 UPDATE 失败（不影响回复）: {}", e.getMessage());
            }
        };
        // ioExecutor 为 null 时（纯单测手工构造）回落 commonPool，保持旧行为
        if (ioExecutor != null) {
            java.util.concurrent.CompletableFuture.runAsync(task, ioExecutor);
        } else {
            java.util.concurrent.CompletableFuture.runAsync(task);
        }
    }

    /**
     * 每日衰减（ActiveChatTask 每日 4:00 调用，PLAN §2.2）：
     * memoryDecayDays 天未访问的记忆 weight - memoryDecay（兜底 0）；归零后归档不物理删除。
     * 异常由调用方捕获后跳过当日，次日继续（PLAN §2.6）。
     */
    public void decayMemories() {
        if (!weightColumnReady()) {
            return;
        }
        int decayed = memoryMapper.decayWeights(Math.max(0, bot.getMemoryDecay()), Math.max(1, bot.getMemoryDecayDays()));
        int archived = memoryMapper.archiveDepleted();
        promptCache.clear(); // 衰减/归档后全局失效
        log.info("🧠 记忆衰减完成：{} 条 {} 天未访问的记忆权重 -{}，{} 条权重归零已归档",
                decayed, bot.getMemoryDecayDays(), bot.getMemoryDecay(), archived);
    }

    /* ==================== 内部工具 ==================== */

    /**
     * 统一"WHERE 过滤 + 排序 + LIMIT 5"出口：
     * weight 列就绪 → 综合分排序；否则（含综合分 SQL 当场失败）退回旧版 importance + created_at 排序。
     */
    private List<BotMemory> selectTop(long userId, boolean keywordPath, List<String> keywords) {
        if (weightColumnReady()) {
            try {
                return memoryMapper.selectList(baseWrapper(userId, keywordPath, keywords)
                        .last(SCORE_ORDER_LIMIT + TOP_N)); // 常量拼接，无注入面
            } catch (Exception e) {
                if (isUnknownColumn(e)) {
                    weightReady = false;
                    log.warn("🧠 综合分排序探测到 weight 列缺失（未执行 P2 DDL），已退回旧版 importance+时间排序");
                } else {
                    log.warn("🧠 综合分排序失败，本轮退回旧版排序: {}", e.getMessage());
                }
            }
        }
        return memoryMapper.selectList(baseWrapper(userId, keywordPath, keywords)
                .orderByDesc(BotMemory::getImportance)
                .orderByDesc(BotMemory::getCreatedAt)
                .last("LIMIT " + TOP_N));
    }

    /** WHERE 部分独立构建：排序分支各自拼接 .last(...)，避免 wrapper 复用导致 SQL 拼接两段 ORDER BY */
    private LambdaQueryWrapper<BotMemory> baseWrapper(long userId, boolean keywordPath, List<String> keywords) {
        LambdaQueryWrapper<BotMemory> qw = new LambdaQueryWrapper<BotMemory>()
                .eq(BotMemory::getUserId, userId)
                .eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED);
        if (keywordPath && keywords != null && !keywords.isEmpty()) {
            qw.and(w -> {
                for (int i = 0; i < keywords.size(); i++) {
                    String kw = keywords.get(i);
                    if (i > 0) w.or();
                    w.and(x -> x.like(BotMemory::getContent, kw)
                              .or().like(BotMemory::getTags, kw));
                }
            });
        }
        return qw;
    }

    /** weight 列可用性探测（带缓存）：结果为 false 时 P2 功能整体静默退化为旧版行为 */
    private boolean weightColumnReady() {
        Boolean cached = weightReady;
        if (cached != null) {
            return cached;
        }
        try {
            memoryMapper.selectObjs(new QueryWrapper<BotMemory>().select("weight").last("LIMIT 1"));
            weightReady = true;
            log.info("🧠 记忆权重列就绪，综合分排序生效（P2）");
            return true;
        } catch (Exception e) {
            if (isUnknownColumn(e)) {
                // 确定性缺列：落缓存，此后不再探测（执行 DDL 后重启生效）
                weightReady = false;
                log.warn("🧠 bot_memory 缺少 weight 列（未执行 sql/p2_memory_weight.sql），记忆功能按旧版 importance+时间 排序运行，其余不受影响");
            } else {
                // 连接抖动等临时故障：不落缓存，下次再探
                log.warn("🧠 weight 列探测失败（连接抖动？），本轮按旧版排序: {}", e.getMessage());
            }
            return false;
        }
    }

    /** 沿 cause 链找 MySQL "Unknown column"（错误码 1054），与驱动异常包装方式解耦 */
    private static boolean isUnknownColumn(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("Unknown column")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 轻量中文关键词提取（零第三方分词依赖）：
     * 整句前 12 字 + 2 字滑窗 bigram，控制在 8 个以内。
     * 后续若引入分词器（如 HanLP），只需替换本方法。
     */
    private List<String> extractKeywords(String input) {
        if (input == null || input.isBlank()) return List.of();
        String clean = input.replaceAll("[\\p{P}\\s]+", "");
        if (clean.length() < 2) return List.of();

        LinkedHashSet<String> kws = new LinkedHashSet<>();
        kws.add(clean.substring(0, Math.min(12, clean.length())));
        for (int i = 0; i + 2 <= clean.length() && kws.size() < MAX_KEYWORDS; i++) {
            kws.add(clean.substring(i, i + 2));
        }
        // LIKE 通配符转义（% 与 _），参数化已防注入，这里防语义错乱
        return kws.stream().limit(MAX_KEYWORDS)
                .map(k -> k.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_"))
                .toList();
    }

    private String normalizeType(String type) {
        if (type == null) return null;
        String t = type.trim().toLowerCase();
        return VALID_TYPES.contains(t) ? t : null;
    }

    private int clampImportance(Integer v) {
        return v == null ? 3 : Math.max(1, Math.min(5, v));
    }

    private String normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) return null;
        LinkedHashSet<String> set = new LinkedHashSet<>();
        for (String t : tags) {
            if (t == null) continue;
            String s = t.trim();
            if (!s.isEmpty()) set.add(s);
            if (set.size() >= MAX_TAGS) break;
        }
        if (set.isEmpty()) return null;
        String joined = String.join(",", set);
        return joined.length() > TAGS_MAX_LEN ? joined.substring(0, TAGS_MAX_LEN) : joined;
    }

    /** 软容量保护：未归档超上限时，归档"重要度最低、最旧"的 50 条（不物理删除） */
    private void enforceCapacity(long userId) {
        Long total = memoryMapper.selectCount(new LambdaQueryWrapper<BotMemory>()
                .eq(BotMemory::getUserId, userId)
                .eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED));
        if (total == null || total <= CAPACITY_PER_USER) return;

        List<BotMemory> victims = memoryMapper.selectList(new LambdaQueryWrapper<BotMemory>()
                .eq(BotMemory::getUserId, userId)
                .eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED)
                .orderByAsc(BotMemory::getImportance)
                .orderByAsc(BotMemory::getCreatedAt)
                .last("LIMIT 50"));
        // 2026-12-02 修复：原实现 forEach + updateById，50 条 = 50 次单行 UPDATE（跑在消息线程上）。
        // 合并成一条 IN 更新；id 为空时直接跳过，避免拼出 WHERE id IN () 的非法 SQL。
        List<Long> ids = victims.stream().map(BotMemory::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        int archived = memoryMapper.archiveByIds(ids);
        log.info("🗜️ 用户 {} 记忆超容，已归档 {} 条低价值旧记忆", userId, archived);
    }

    private String typeLabel(String type) {
        return switch (type == null ? "" : type) {
            case BotMemory.TYPE_EVENT -> "事件";
            case BotMemory.TYPE_FACT_USER -> "主人";
            case BotMemory.TYPE_PROMISE -> "约定";
            case BotMemory.TYPE_SELF_FLAG -> "自我";
            default -> "记忆";
        };
    }
}
