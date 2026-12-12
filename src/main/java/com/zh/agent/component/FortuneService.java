package com.zh.agent.component;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Random;

/**
 * 每日运势的确定性生成器。
 *
 * <p>以用户与日期为种子生成，同一天固定不变，避免用户反复问同一件事拿到不同结果。
 */
public final class FortuneService {

    private FortuneService() {
    }

    public record Dim(String name, int value) {
    }

    public record Fortune(int score, List<Dim> dims, int luckyNumber, String luckyColor,
                          String sign, String doText, String dontText) {
    }

    private static final List<String> DIM_NAMES = List.of("恋爱", "学业·事业", "财运", "健康", "干饭");
    private static final List<String> SIGNS = List.of(
            "今天的你，是被幸运女神摸过头的程度",
            "运气像猫尾巴一样，扫到什么什么好事",
            "宜低调攒运，别到处立 flag",
            "今天的小确幸藏在第三口奶茶里",
            "风有点大，适合把霉运都吹跑",
            "好运在路上堵车了，晚点到但一定到",
            "别小看今天，它是明天的幸运前一天",
            "星星排列成猫爪形状，主吉利",
            "今天的欧气余额充足，放心花",
            "有点小倒霉，但抱一下就能充值",
            "宇宙今天心情不错，顺手帮你了一把",
            "运势平稳，适合把想做的事做掉");
    private static final List<String> COLORS = List.of(
            "星尘紫", "月光白", "樱花粉", "深海蓝", "抹茶绿",
            "焦糖棕", "落日橙", "霓虹青", "奶咖色", "雾灰");
    private static final List<String> DOS = List.of(
            "摸鱼", "午睡", "贴贴", "早睡", "吃甜的", "夸自己一句",
            "整理桌面", "听歌", "出门走走", "撸猫", "喝水", "说真话");
    private static final List<String> DONTS = List.of(
            "熬夜", "乱立 flag", "喝冰的", "熬夜（说了两遍）", "钻牛角尖",
            "点开购物车", "和秤吵架", "空腹出门", "删库", "赌气", "暴饮暴食", "翻旧账");

    public static Fortune of(long userId, LocalDate date) {
        // 种子只含「谁、哪天」：同一天反复问必须给出同一份运势，否则会被当成瞎编。
        Random r = new Random(userId * 1_000_003L + date.toEpochDay());
        List<Dim> dims = DIM_NAMES.stream().map(n -> new Dim(n, 10 + r.nextInt(91))).toList();
        int score = (int) Math.round(dims.stream().mapToInt(Dim::value).average().orElse(0));
        return new Fortune(score, dims,
                r.nextInt(100), COLORS.get(r.nextInt(COLORS.size())),
                SIGNS.get(r.nextInt(SIGNS.size())),
                DOS.get(r.nextInt(DOS.size())), DONTS.get(r.nextInt(DONTS.size())));
    }

    public static String tier(int score) {
        if (score >= 85) return "大吉✨";
        if (score >= 70) return "吉";
        if (score >= 50) return "中吉";
        if (score >= 30) return "平";
        return "凶";
    }

    public static String render(Fortune f, LocalDate date) {
        StringBuilder sb = new StringBuilder("🔮 今日运势（")
                .append(date.format(DateTimeFormatter.ofPattern("M月d日"))).append("）\n");
        sb.append("综合：").append(f.score()).append(" · ").append(tier(f.score())).append("\n");
        for (int i = 0; i < f.dims().size(); i++) {
            Dim d = f.dims().get(i);
            sb.append(i == 0 ? "" : "｜").append(d.name()).append(" ").append(d.value());
        }
        sb.append("\n📜 签语：").append(f.sign());
        sb.append("\n🍀 幸运数字 ").append(f.luckyNumber()).append(" · 幸运色 ").append(f.luckyColor());
        sb.append("\n✅ 宜：").append(f.doText()).append("　🚫 忌：").append(f.dontText());
        if ("凶".equals(tier(f.score()))) {
            sb.append("\n（摸摸头，明天会好起来的喵）");
        }
        return sb.toString();
    }
}
