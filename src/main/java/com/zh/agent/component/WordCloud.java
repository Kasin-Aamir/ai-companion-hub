package com.zh.agent.component;

import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 聊天词云的分词与统计。
 *
 * <p>中文没有空格，按连续汉字切段并过滤高频虚词，才能让词云反映用户在聊什么，
 * 而不是被「的了吗」这类停用字占满。
 */
public final class WordCloud {

    private WordCloud() {
    }

    public record Word(String text, long count) {
    }

    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9]+|[\\u4e00-\\u9fff]+");

    private static final Set<String> STOP_CHARS = Set.of(
            "的", "了", "吗", "呢", "吧", "呀", "哦", "嗯", "啦", "呗", "哈", "嘛", "么", "啊",
            "你", "我", "他", "她", "它", "这", "那", "就", "都", "是", "不", "有", "没", "很",
            "也", "在", "和", "跟", "对", "被", "把", "个", "一", "说", "要", "会", "能", "好");

    public static final int MIN_SAMPLES = 4;

    private static final String[] NOISE_PREFIXES = {"（系统", "(系统", "[系统", "[CQ:"};

    public static List<Word> topWords(List<String> contents, int topN) {
        int nonEmpty = 0;
        if (contents != null) {
            for (String c : contents) {
                if (isReal(c)) nonEmpty++;
            }
        }
        // 样本太少时词频没有意义，不展示比给出一堆「只出现一次」的词更像词云。
        if (nonEmpty < MIN_SAMPLES) return List.of();
        int n = Math.max(1, Math.min(topN, 20));
        Map<String, Long> counts = new HashMap<>();
        for (String content : contents) {
            if (!isReal(content)) continue;
            for (String seg : SEGMENT.matcher(content).results().map(m -> m.group()).toList()) {
                if (seg.matches("[A-Za-z0-9]+")) {
                    counts.merge(seg.toLowerCase(), 1L, Long::sum);
                } else if (seg.length() >= 2) {
                    // 没有分词器，用二元组近似：既能看出在聊什么，又不会碎成一堆单字噪音。
                    for (int i = 0; i + 1 < seg.length(); i++) {
                        String bigram = seg.substring(i, i + 2);
                        if (STOP_CHARS.contains(bigram.substring(0, 1))
                                || STOP_CHARS.contains(bigram.substring(1, 2))) continue;
                        counts.merge(bigram, 1L, Long::sum);
                    }
                }
            }
        }
        return counts.entrySet().stream()
                .sorted(Comparator.<Map.Entry<String, Long>>comparingLong(Map.Entry::getValue).reversed()
                        .thenComparing(Map.Entry::getKey))
                .limit(n)
                .map(e -> new Word(e.getKey(), e.getValue()))
                .collect(Collectors.toList());
    }

    static boolean isReal(String s) {
        if (s == null || s.isBlank()) return false;
        // 系统提示与 CQ 码不是用户说的话，混进来会占满词云。
        for (String p : NOISE_PREFIXES) {
            if (s.startsWith(p)) return false;
        }
        return true;
    }

    public static String render(List<Word> words, int days) {
        StringBuilder sb = new StringBuilder("🔥 近 ").append(days).append(" 天聊得最多的词：");
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            sb.append("\n").append(i + 1).append(". ").append(w.text()).append(" ×").append(w.count());
        }
        return sb.toString();
    }
}
