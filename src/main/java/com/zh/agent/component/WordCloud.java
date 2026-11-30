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
 * 聊天词云（§15.6，纯函数·铁律⑤配单测）：把一段时间的聊天文本聚成 TopN 词。
 * <p>
 * 中文无空格，简单可靠的做法：拉丁/数字串整取为词，连续汉字滑窗取二元组；
 * 含停用字的二元组丢弃（单字信息量太低，一律不取）。计数纯内存、排序稳定
 * （次数降序 → 词字典序），同人同数据恒同结果。
 */
public final class WordCloud {

    private WordCloud() {
    }

    /** 一个上榜词 */
    public record Word(String text, long count) {
    }

    /** 拉丁词与汉字串的分段（词 = 拉丁数字串；汉字串再切二元组） */
    private static final Pattern SEGMENT = Pattern.compile("[A-Za-z0-9]+|[\\u4e00-\\u9fff]+");

    /** 停用单字：出现在二元组任一位即弃（虚词/代词/常用口字） */
    private static final Set<String> STOP_CHARS = Set.of(
            "的", "了", "吗", "呢", "吧", "呀", "哦", "嗯", "啦", "呗", "哈", "嘛", "么", "啊",
            "你", "我", "他", "她", "它", "这", "那", "就", "都", "是", "不", "有", "没", "很",
            "也", "在", "和", "跟", "对", "被", "把", "个", "一", "说", "要", "会", "能", "好");

    /** 长度下限：少于 4 条素材不出榜（样本太小没意义，调用方降级回落） */
    public static final int MIN_SAMPLES = 4;

    /** 系统注入消息前缀（真库脏点，2026-11-06 校准：戳一戳/触摸提示会进 chat_log，不属聊天文本） */
    private static final String[] NOISE_PREFIXES = {"（系统", "(系统", "[系统", "[CQ:"};

    /**
     * 聚 TopN 词。
     *
     * @param contents 聊天文本（用户+bot 都算；空串/纯标点自动忽略）
     * @param topN     上榜数量（clamp 1~20）
     * @return 榜单；素材少于 {@link #MIN_SAMPLES} 条返回空列表（降级信号）
     */
    public static List<Word> topWords(List<String> contents, int topN) {
        int nonEmpty = 0;
        if (contents != null) {
            for (String c : contents) {
                if (isReal(c)) nonEmpty++;
            }
        }
        if (nonEmpty < MIN_SAMPLES) return List.of();
        int n = Math.max(1, Math.min(topN, 20));
        Map<String, Long> counts = new HashMap<>();
        for (String content : contents) {
            if (!isReal(content)) continue;
            for (String seg : SEGMENT.matcher(content).results().map(m -> m.group()).toList()) {
                if (seg.matches("[A-Za-z0-9]+")) {
                    counts.merge(seg.toLowerCase(), 1L, Long::sum);
                } else if (seg.length() >= 2) {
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

    /** 真实聊天文本判定：非空、且不以系统注入前缀开头（戳一戳/触摸提示不是人话） */
    static boolean isReal(String s) {
        if (s == null || s.isBlank()) return false;
        for (String p : NOISE_PREFIXES) {
            if (s.startsWith(p)) return false;
        }
        return true;
    }

    /** 渲染成聊天文本；空榜由调用方降级，本方法假定非空 */
    public static String render(List<Word> words, int days) {
        StringBuilder sb = new StringBuilder("🔥 近 ").append(days).append(" 天聊得最多的词：");
        for (int i = 0; i < words.size(); i++) {
            Word w = words.get(i);
            sb.append("\n").append(i + 1).append(". ").append(w.text()).append(" ×").append(w.count());
        }
        return sb.toString();
    }
}
