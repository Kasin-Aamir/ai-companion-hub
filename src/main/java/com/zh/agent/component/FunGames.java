package com.zh.agent.component;

import java.util.Random;

/**
 * 小游戏与选项拆分的纯函数集合。
 *
 * <p>所有随机都以外部传入的 Random 驱动，便于测试时固定种子复现结果。
 */
public final class FunGames {

    private FunGames() {
    }

    public static final String[] RPS = {"石头", "剪刀", "布"};

    public static int rollDice(Random r, int sides) {
        // 夹在 2..100：面数可能来自指令或配置，离谱值会把文案撑爆。
        int s = sides < 2 ? 6 : Math.min(sides, 100);
        return r.nextInt(s) + 1;
    }

    public static String rpsHand(Random r) {
        return RPS[r.nextInt(RPS.length)];
    }

    public static String flipCoin(Random r) {
        return r.nextBoolean() ? "正面" : "反面";
    }

    public static java.util.List<String> splitOptions(String message) {
        if (message == null) return java.util.List.of();
        String s = message;
        // 先剥掉「帮我选」这类指令词和首尾标点，剩下的才是候选，否则选项里会混进问句本身。
        for (String trigger : new String[]{"帮我选", "选哪个", "选啥", "怎么选", "选一个", "选择困难", "好纠结",
                "我该", "到底是", "到底"}) {
            s = s.replace(trigger, "");
        }
        s = s.replaceAll("[？?！!。～~：:\\s]+$", "").trim();
        s = s.replaceAll("^[？?！!。～~：:、，,\\s]+", "").trim();
        if (s.isEmpty()) return java.util.List.of();
        java.util.List<String> parts = java.util.Arrays.stream(
                        s.split("还是|或者|、|，|,|(?i)\\s+or\\s+|(?i)\\s+vs\\s+"))
                .map(String::trim).filter(p -> !p.isEmpty()).toList();
        // 少于两个分支说明只是普通提问，不当作「让我选一个」来处理。
        return parts.size() >= 2 ? parts : java.util.List.of();
    }

    public static String choose(java.util.List<String> options, Random r) {
        return options.get(r.nextInt(options.size()));
    }

    public static int rpsJudge(String userMove, String herHand) {
        int u = indexOf(userMove);
        int h = indexOf(herHand);
        if (u < 0 || h < 0) return -2;
        if (u == h) return 0;

        // 差值取模判断胜负：u 比 h 小一位（布克石头、石头克剪刀、剪刀克布）就是用户赢。
        return (u - h + 3) % 3 == 2 ? 1 : -1;
    }

    private static int indexOf(String move) {
        if (move == null) return -1;
        for (int i = 0; i < RPS.length; i++) {
            if (move.contains(RPS[i])) return i;
        }
        return -1;
    }
}
