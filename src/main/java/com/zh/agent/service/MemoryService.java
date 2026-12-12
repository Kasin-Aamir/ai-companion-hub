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
 * 长期记忆的存储、召回与缓存。
 *
 * <p>召回结果按用户做短时缓存，是因为同一轮对话里提示词拼装可能多次读取；
 * 缓存以「写入/归档」为失效点，保证用户刚说的话下一轮就能被看到。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MemoryService {

    private final BotMemoryMapper memoryMapper;
    private final QQBotProperties bot;

    @jakarta.annotation.Resource(name = "ioExecutor")
    private java.util.concurrent.ExecutorService ioExecutor;

    private static final int TOP_N = 5;
    private static final int CONTENT_MAX_LEN = 500;
    private static final int MAX_TAGS = 3;
    private static final int TAGS_MAX_LEN = 200;
    private static final int MAX_KEYWORDS = 8;
    private static final long CAPACITY_PER_USER = 1000;

    private static final String SCORE_ORDER_LIMIT =
            // 打分公式与 MemoryScore 保持一致，下沉到 SQL 是为了「先排序再取前 N 条」，
            // 不必把整张表拉回内存再排。
            "ORDER BY (weight + importance * 5 - DATEDIFF(NOW(), COALESCE(last_access_time, created_at)) * 2) DESC LIMIT ";

    private static final Set<String> VALID_TYPES = Set.of(
            BotMemory.TYPE_EVENT, BotMemory.TYPE_FACT_USER,
            BotMemory.TYPE_PROMISE, BotMemory.TYPE_SELF_FLAG);

    private volatile Boolean weightReady;

    public boolean saveMemory(long userId, MemoryItem item) {
        if (item == null || item.getContent() == null || item.getContent().isBlank()) {
            return false;
        }
        String type = normalizeType(item.getType());
        if (type == null) {
            log.warn("非法记忆类型 [{}]，跳过: {}", item.getType(), item.getContent());
            return false;
        }
        String content = item.getContent().trim().replaceAll("\\s+", " ");
        if (content.length() > CONTENT_MAX_LEN) {
            content = content.substring(0, CONTENT_MAX_LEN);
        }
        String tags = normalizeTags(item.getTags());

        BotMemory m = new BotMemory();
        m.setUserId(userId);
        m.setMemType(type);
        m.setContent(content);
        m.setTags(tags);
        m.setImportance(clampImportance(item.getImportance()));
        m.setCreatedAt(LocalDateTime.now());
        m.setArchived(BotMemory.NOT_ARCHIVED);

        if (weightColumnReady()) {
            m.setWeight(Math.max(0, bot.getMemoryWeightInit()));
        }
        int inserted = memoryMapper.insertIfAbsent(m);
        // 去重交给唯一索引：同一件事换个说法被反复记下，记忆库很快会变成流水账。
        if (inserted == 0) {
            log.info("重复记忆，跳过: {}", content);
            return false;
        }

        enforceCapacity(userId);
        promptCache.remove(userId);
        return true;
    }

    public int saveMemories(long userId, List<MemoryItem> items) {
        if (items == null || items.isEmpty()) return 0;
        int saved = 0;
        for (MemoryItem item : items) {
            if (saveMemory(userId, item)) saved++;
        }
        return saved;
    }

    public int archiveByOrdinals(long userId, List<Integer> ordinals, List<Long> ids) {
        List<Long> target = com.zh.agent.component.MemorySupersede.resolve(ordinals, ids);
        if (target.isEmpty()) return 0;
        int archived = memoryMapper.archiveSuperseded(userId, target);
        if (archived > 0) {
            promptCache.remove(userId);
            log.info("supersede 归档 {} 条旧记忆 userId={} ordinals={}", archived, userId, ordinals);
        }
        return archived;
    }

    public List<BotMemory> retrieveMemories(long userId, String recentInput) {
        List<String> keywords = extractKeywords(recentInput);
        // 关键词命中优先：命中说明这句话和那几条记忆直接相关；
        // 没命中才回落到全局权重，否则每次召回都在奖励同一批高分记忆，其余永远沉底。
        if (!keywords.isEmpty()) {
            List<BotMemory> hit = selectTop(userId, true, keywords);
            if (!hit.isEmpty()) {

                boostMemories(hit.stream().map(BotMemory::getId).filter(Objects::nonNull).toList());
                return hit;
            }
        }
        return selectTop(userId, false, null);
    }

    public String retrieveMemoriesPrompt(long userId, String recentInput) {

        long now = System.currentTimeMillis();
        // 一次回复里可能多次取提示词，60 秒内复用同一份：省一次查库，也保证同一轮看到的是同一批记忆。
        CachedPrompt cached = promptCache.get(userId);
        if (cached != null && now - cached.at() < PROMPT_CACHE_TTL_MS) {
            return cached.prompt();
        }
        BuiltPrompt built = buildMemoriesPrompt(userId, recentInput);
        if (promptCache.size() > PROMPT_CACHE_MAX) {
            promptCache.clear();
        }
        promptCache.put(userId, new CachedPrompt(built.prompt(), built.ids(), now));
        return built.prompt();
    }

    public List<Long> recentMemoryIds(long userId) {
        CachedPrompt c = promptCache.get(userId);
        return c == null ? List.of() : c.ids();
    }

    private record CachedPrompt(String prompt, List<Long> ids, long at) {
    }

    private record BuiltPrompt(String prompt, List<Long> ids) {
    }

    private static final long PROMPT_CACHE_TTL_MS = 60_000;
    private static final int PROMPT_CACHE_MAX = 2_000;
    private final java.util.Map<Long, CachedPrompt> promptCache = new java.util.concurrent.ConcurrentHashMap<>();

    private BuiltPrompt buildMemoriesPrompt(long userId, String recentInput) {
        List<BotMemory> list = retrieveMemories(userId, recentInput);
        if (list.isEmpty()) return new BuiltPrompt("", List.of());
        StringBuilder sb = new StringBuilder("【历史记忆】以下是你们过去的重要记忆，可自然引用，不要逐条复读；\n"
                + "已经反复提过的事不要再主动提起（尤其是旧承诺、旧抱怨），除非对方先提到；同一条记忆不要连续多轮引用。\n");

        List<Long> ids = new ArrayList<>(list.size());
        int i = 1;
        for (BotMemory m : list) {
            String content = m.getContent() == null ? "" : m.getContent();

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

    public void boostMemories(List<Long> ids) {
        if (ids == null || ids.isEmpty() || !weightColumnReady()) {
            return;
        }
        int boost = Math.max(0, bot.getMemoryBoost());
        int max = Math.max(1, bot.getMemoryWeightMax());
        Runnable task = () -> {
            try {
                int n = memoryMapper.boostWeights(ids, boost, max);
                log.info("召回强化：{} 条记忆权重 +{}（封顶 {}）并刷新访问时间", n, boost, max);
            } catch (Exception e) {
                log.warn("记忆强化 UPDATE 失败（不影响回复）: {}", e.getMessage());
            }
        };

        if (ioExecutor != null) {
            java.util.concurrent.CompletableFuture.runAsync(task, ioExecutor);
        } else {
            java.util.concurrent.CompletableFuture.runAsync(task);
        }
    }

    public void decayMemories() {
        if (!weightColumnReady()) {
            return;
        }
        int decayed = memoryMapper.decayWeights(Math.max(0, bot.getMemoryDecay()), Math.max(1, bot.getMemoryDecayDays()));
        int archived = memoryMapper.archiveDepleted();
        promptCache.clear();
        log.info("记忆衰减完成：{} 条 {} 天未访问的记忆权重 -{}，{} 条权重归零已归档",
                decayed, bot.getMemoryDecayDays(), bot.getMemoryDecay(), archived);
    }

    private List<BotMemory> selectTop(long userId, boolean keywordPath, List<String> keywords) {
        if (weightColumnReady()) {
            try {
                return memoryMapper.selectList(baseWrapper(userId, keywordPath, keywords)
                        .last(SCORE_ORDER_LIMIT + TOP_N));
            } catch (Exception e) {
                if (isUnknownColumn(e)) {
                    weightReady = false;
                    log.warn("综合分排序探测到 weight 列缺失（未执行 P2 DDL），已退回旧版 importance+时间排序");
                } else {
                    log.warn("综合分排序失败，本轮退回旧版排序: {}", e.getMessage());
                }
            }
        }
        return memoryMapper.selectList(baseWrapper(userId, keywordPath, keywords)
                .orderByDesc(BotMemory::getImportance)
                .orderByDesc(BotMemory::getCreatedAt)
                .last("LIMIT " + TOP_N));
    }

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

    private boolean weightColumnReady() {
        Boolean cached = weightReady;
        if (cached != null) {
            return cached;
        }
        // 只探测一次并缓存结果：老库没跑 DDL 时，每轮都探测等于每轮白付一次异常开销。
        try {
            memoryMapper.selectObjs(new QueryWrapper<BotMemory>().select("weight").last("LIMIT 1"));
            weightReady = true;
            log.info("记忆权重列就绪，综合分排序生效（P2）");
            return true;
        } catch (Exception e) {
            if (isUnknownColumn(e)) {

                weightReady = false;
                log.warn("bot_memory 缺少 weight 列（未执行 sql/p2_memory_weight.sql），记忆功能按旧版 importance+时间 排序运行，其余不受影响");
            } else {

                log.warn("weight 列探测失败（连接抖动？），本轮按旧版排序: {}", e.getMessage());
            }
            return false;
        }
    }

    private static boolean isUnknownColumn(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("Unknown column")) {
                return true;
            }
        }
        return false;
    }

    private List<String> extractKeywords(String input) {
        if (input == null || input.isBlank()) return List.of();
        String clean = input.replaceAll("[\\p{P}\\s]+", "");
        if (clean.length() < 2) return List.of();

        LinkedHashSet<String> kws = new LinkedHashSet<>();
        kws.add(clean.substring(0, Math.min(12, clean.length())));
        for (int i = 0; i + 2 <= clean.length() && kws.size() < MAX_KEYWORDS; i++) {
            kws.add(clean.substring(i, i + 2));
        }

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

    private void enforceCapacity(long userId) {
        Long total = memoryMapper.selectCount(new LambdaQueryWrapper<BotMemory>()
                .eq(BotMemory::getUserId, userId)
                .eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED));
        if (total == null || total <= CAPACITY_PER_USER) return;
        // 只在上限被突破时才做淘汰，并挑重要度最低的一批归档：
        // 删最新会丢掉刚发生的事，删最旧又可能删掉长期有用的信息。
        List<BotMemory> victims = memoryMapper.selectList(new LambdaQueryWrapper<BotMemory>()
                .eq(BotMemory::getUserId, userId)
                .eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED)
                .orderByAsc(BotMemory::getImportance)
                .orderByAsc(BotMemory::getCreatedAt)
                .last("LIMIT 50"));

        List<Long> ids = victims.stream().map(BotMemory::getId).filter(Objects::nonNull).toList();
        if (ids.isEmpty()) {
            return;
        }
        int archived = memoryMapper.archiveByIds(ids);
        log.info("用户 {} 记忆超容，已归档 {} 条低价值旧记忆", userId, archived);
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
