package com.zh.agent.component;

import com.zh.entity.ChatLog;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;

/**
 * 从历史聊天里挑选可回味的片段。
 *
 * <p>只挑长度适中且未被近期引用过的消息，既能唤起共同记忆，
 * 又不会把刚说过的话重复搬出来。
 */
public final class FlashbackPicker {

    private FlashbackPicker() {
    }

    public record Params(int minLength, int maxLength, int maxPick) {
    }

    public record Picked(String content, LocalDateTime time, int daysAgo) {
    }

    public static final Params DEFAULT_PARAMS = new Params(4, 120, 3);

    public static Params sanitize(Integer minLength, Integer maxLength, Integer maxPick) {
        int lo = minLength == null ? DEFAULT_PARAMS.minLength() : Math.max(1, Math.min(500, minLength));
        int hi = maxLength == null ? DEFAULT_PARAMS.maxLength() : Math.max(lo, Math.min(500, maxLength));
        int pick = maxPick == null ? DEFAULT_PARAMS.maxPick() : Math.max(1, Math.min(10, maxPick));
        return new Params(lo, hi, pick);
    }

    public static boolean isInteresting(String content, Params p) {
        if (content == null) return false;
        String s = content.trim();
        if (s.length() < p.minLength() || s.length() > p.maxLength()) return false;
        String lower = s.toLowerCase();
        // 链接、CQ 码、指令前缀都不是聊天内容，捞出来只会让人莫名其妙。
        if (lower.contains("[cq:") || lower.contains("http://") || lower.contains("https://")) return false;

        if (s.startsWith("!") || s.startsWith("/") || s.startsWith("#") || s.startsWith("[")) return false;

        if (s.chars().noneMatch(Character::isLetterOrDigit)) return false;
        if (s.contains("提醒我") || s.contains("我的成就") || s.contains("今日运势")
                || s.contains("发说说") || s.contains("发朋友圈")) return false;
        return true;
    }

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

        java.util.Map<Integer, List<Integer>> buckets = new java.util.TreeMap<>();
        for (int i : idx) buckets.computeIfAbsent(daysAgoOf.get(i), k -> new ArrayList<>()).add(i);
        Random rnd = new Random(seed);
        for (java.util.Map.Entry<Integer, List<Integer>> e : buckets.entrySet()) {
            List<Integer> users = new ArrayList<>(), assistants = new ArrayList<>();
            for (int i : e.getValue()) {
                ("user".equals(candidates.get(i).getRole()) ? users : assistants).add(i);
            }
            // 同一天内把两个角色各自打散，再按「先你说、后我回」拼接：
            // 直接混排容易出现三条全是我说的话，回味起来像自言自语。
            java.util.Collections.shuffle(users, rnd);
            java.util.Collections.shuffle(assistants, rnd);
            e.getValue().clear();
            e.getValue().addAll(users);
            e.getValue().addAll(assistants);
        }

        List<Integer> roundOrder = new ArrayList<>(buckets.keySet());
        List<Integer> result = new ArrayList<>();
        // 按天轮转取样，而不是按时间顺序取前几条：否则回忆会全挤在同一天。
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

    static String stripEmotionTag(String content) {
        if (content == null) return "";
        return content.replaceAll("\\s*\\[[a-zA-Z_]{2,12}]\\s*$", "").trim();
    }

    public static java.time.LocalDate nearestActiveDay(java.util.Map<java.time.LocalDate, Long> dailyCounts,
                                                       java.time.LocalDate today, int minAgeDays, int windowDays) {
        if (dailyCounts == null || dailyCounts.isEmpty()) return null;
        // 从「至少 minAgeDays 天前」开始往后找第一个有聊天的日期：
        // 刚说过的话不叫回忆，太久远的又大多已断档。
        for (int i = 0; i < Math.max(1, windowDays); i++) {
            java.time.LocalDate d = today.minusDays((long) minAgeDays + i);
            Long c = dailyCounts.get(d);
            if (c != null && c > 0) return d;
        }
        return null;
    }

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

    static String normalize(String content) {
        return content == null ? "" : content.trim().toLowerCase().replaceAll("\\s+", " ");
    }
}
