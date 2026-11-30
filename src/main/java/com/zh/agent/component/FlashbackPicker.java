package com.zh.agent.component;

import com.zh.entity.ChatLog;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * 回忆杀（§16 时光回忆，纯函数·铁律⑤配单测）。
 * <p>
 * 从历史聊天里挑"有意思的旧消息"：过滤指令/链接/CQ 码/过短过长，按内容去重，
 * 再以 seed=userId+epochDay(+attempt*7919 重摇) 洗牌——同人同天问几遍结果恒定
 * （同 §15 约定），"再来点"换 attempt 才换一批。无 IO、无状态、不依赖 Spring。
 */
public final class FlashbackPicker {

    private FlashbackPicker() {
    }

    /** 挑选参数（来自 bot.flashback* 配置，clamp 后使用） */
    public record Params(int minLength, int maxLength, int maxPick) {
    }

    /** 一条被选中的回忆：内容 + 消息时间 + 距今天数 */
    public record Picked(String content, LocalDateTime time, int daysAgo) {
    }

    /** 默认参数（配置缺失时的兜底） */
    public static final Params DEFAULT_PARAMS = new Params(4, 120, 3);

    /** clamp 配置参数到合法区间（防配坏：长度 1~500，条数 1~10） */
    public static Params sanitize(Integer minLength, Integer maxLength, Integer maxPick) {
        int lo = minLength == null ? DEFAULT_PARAMS.minLength() : Math.max(1, Math.min(500, minLength));
        int hi = maxLength == null ? DEFAULT_PARAMS.maxLength() : Math.max(lo, Math.min(500, maxLength));
        int pick = maxPick == null ? DEFAULT_PARAMS.maxPick() : Math.max(1, Math.min(10, maxPick));
        return new Params(lo, hi, pick);
    }

    /**
     * 判断一条消息是否"值得回忆"：非指令、无 CQ 码/链接、长度落在窗口内。
     * bot 自己的长回复（assistant）也算回忆素材，但判定与 user 完全一致（更短的闲聊回不进来）。
     */
    public static boolean isInteresting(String content, Params p) {
        if (content == null) return false;
        String s = content.trim();
        if (s.length() < p.minLength() || s.length() > p.maxLength()) return false;
        String lower = s.toLowerCase();
        if (lower.contains("[cq:") || lower.contains("http://") || lower.contains("https://")) return false;
        // 指令形态：! / 开头、纯表情、提醒/说说/成就等指令命中词直接排除
        if (s.startsWith("!") || s.startsWith("/") || s.startsWith("#") || s.startsWith("[")) return false;
        // 纯标点/纯表情（一个字母数字汉字都没有）不算回忆素材
        if (s.chars().noneMatch(Character::isLetterOrDigit)) return false;
        if (s.contains("提醒我") || s.contains("我的成就") || s.contains("今日运势")
                || s.contains("发说说") || s.contains("发朋友圈")) return false;
        return true;
    }

    /**
     * 从多天的候选里挑回忆：先过滤 isInteresting + 去重，再按天桶轮转取样
     * （每个 daysAgo 桶最多出 1 条，轮完一轮还有名额则再进一轮），桶内 seed 洗牌。
     *
     * @param candidates 候选消息（含 bot 自己的回复）
     * @param daysAgoOf  每条消息距今天数（与 candidates 一一对应）
     * @param p          挑选参数
     * @param seed       userId+epochDay 派生的随机种子（同天同人结果恒定）
     */
    public static List<Picked> pick(List<ChatLog> candidates, List<Integer> daysAgoOf, Params p, long seed) {
        List<Picked> out = new ArrayList<>();
        if (candidates == null || daysAgoOf == null || candidates.size() != daysAgoOf.size()) return out;
        if (p == null || p.maxPick() <= 0) return out;

        Set<String> seen = new HashSet<>();
        List<Integer> idx = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            ChatLog log = candidates.get(i);
            if (log == null || !isInteresting(log.getContent(), p)) continue;
            String key = normalize(log.getContent());
            if (!seen.add(key)) continue;
            idx.add(i);
        }
        if (idx.isEmpty()) return out;

        // 按天桶分组（桶号 = daysAgo）：桶内 user 发言洗牌排前、assistant 洗牌垫后
        // （两段各自 seed 洗牌 → 同天同人恒定，user 素材优先入选）
        java.util.Map<Integer, List<Integer>> buckets = new java.util.TreeMap<>();
        for (int i : idx) buckets.computeIfAbsent(daysAgoOf.get(i), k -> new ArrayList<>()).add(i);
        Random rnd = new Random(seed);
        for (java.util.Map.Entry<Integer, List<Integer>> e : buckets.entrySet()) {
            List<Integer> users = new ArrayList<>(), assistants = new ArrayList<>();
            for (int i : e.getValue()) {
                ("user".equals(candidates.get(i).getRole()) ? users : assistants).add(i);
            }
            java.util.Collections.shuffle(users, rnd);
            java.util.Collections.shuffle(assistants, rnd);
            e.getValue().clear();
            e.getValue().addAll(users);
            e.getValue().addAll(assistants);
        }

        // 按天从近到远轮转取样（每桶每轮出 1 条，轮完名额即止）
        List<Integer> roundOrder = new ArrayList<>(buckets.keySet());
        List<Integer> result = new ArrayList<>();
        int round = 0;
        while (result.size() < p.maxPick()) {
            boolean progressed = false;
            for (int day : roundOrder) {
                List<Integer> b = buckets.get(day);
                if (round < b.size()) {
                    result.add(b.get(round));
                    progressed = true;
                    if (result.size() >= p.maxPick()) break;
                }
            }
            if (!progressed) break;
            round++;
        }

        for (int i : result) {
            ChatLog log = candidates.get(i);
            out.add(new Picked(stripEmotionTag(log.getContent()), log.getCreateTime(), daysAgoOf.get(i)));
        }
        return out;
    }

    /** 清洗 bot 历史消息尾巴的情绪标签残留（如「…[angry]」→「…」；chat_log 存的是原始带标签文案） */
    static String stripEmotionTag(String content) {
        if (content == null) return "";
        return content.replaceAll("\\s*\\[[a-zA-Z_]{2,12}]\\s*$", "").trim();
    }

    /**
     * 「N 天前」就近回退选日：从 minAge 天前起向后找 windowDays 天，
     * 返回窗口内**最近 N 天前**且有消息（count ≥ 1）的日期；整段窗口都空返回 null。
     * 兼容数据量少的库（精确 N 天前常为空桶，回退到 N+1/N+2…）。
     *
     * @param dailyCounts 日期 → 当日消息量（缺的日子视为 0）
     */
    public static java.time.LocalDate nearestActiveDay(java.util.Map<java.time.LocalDate, Long> dailyCounts,
                                                       java.time.LocalDate today, int minAgeDays, int windowDays) {
        if (dailyCounts == null || dailyCounts.isEmpty()) return null;
        for (int i = 0; i < Math.max(1, windowDays); i++) {
            java.time.LocalDate d = today.minusDays((long) minAgeDays + i);
            Long c = dailyCounts.get(d);
            if (c != null && c > 0) return d;
        }
        return null;
    }

    /** 渲染成聊天文案；空列表返回 null（调用方回落 LLM 或降级提示） */
    public static String render(List<Picked> picked) {
        if (picked == null || picked.isEmpty()) return null;
        StringBuilder sb = new StringBuilder("📖 回忆杀 · 时光机\n");
        for (Picked p : picked) {
            String preview = p.content();
            if (preview.length() > 80) preview = preview.substring(0, 80) + "…";
            sb.append("・").append(p.daysAgo()).append(" 天前说：「").append(preview).append("」\n");
        }
        sb.append("——那天的我们，居然聊过这个喵。想不想再来点？");
        return sb.toString();
    }

    /** 去重键：小写 + 去空白标点差异 */
    static String normalize(String content) {
        return content == null ? "" : content.trim().toLowerCase().replaceAll("\\s+", " ");
    }
}
