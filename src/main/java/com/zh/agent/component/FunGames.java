package com.zh.agent.component;

import java.util.Random;

/**
 * 趣味小游戏（§15，纯函数·铁律⑤配单测）：掷骰子 / 石头剪刀布。
 * <p>
 * 与运势不同，游戏必须每次都随机 —— Random 由调用方注入（生产传 new Random()，
 * 单测传固定种子），本类不碰时间不碰状态。判定纯函数：石头>剪刀>布>石头。
 */
public final class FunGames {

    private FunGames() {
    }

    public static final String[] RPS = {"石头", "剪刀", "布"};

    /** 掷骰子：返回 1..sides；sides<2 视为 6 */
    public static int rollDice(Random r, int sides) {
        int s = sides < 2 ? 6 : Math.min(sides, 100);
        return r.nextInt(s) + 1;
    }

    /** 她出的拳（从随机源摇一个） */
    public static String rpsHand(Random r) {
        return RPS[r.nextInt(RPS.length)];
    }

    /** 抛硬币：正面 / 反面 */
    public static String flipCoin(Random r) {
        return r.nextBoolean() ? "正面" : "反面";
    }

    /** 拆选项：按 还是/或者/、/，/,/or/vs 切分；剥掉触发词与句尾标点；不足两个非空选项 → 空（调用方回落） */
    public static java.util.List<String> splitOptions(String message) {
        if (message == null) return java.util.List.of();
        String s = message;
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
        return parts.size() >= 2 ? parts : java.util.List.of();
    }

    /** 从拆好的选项里替用户摇一个（options 须非空，由 splitOptions 保证） */
    public static String choose(java.util.List<String> options, Random r) {
        return options.get(r.nextInt(options.size()));
    }

    /** 判定：1 用户赢 / 0 平 / -1 她赢（userMove 不合法返回 -2，调用方自行追问） */
    public static int rpsJudge(String userMove, String herHand) {
        int u = indexOf(userMove);
        int h = indexOf(herHand);
        if (u < 0 || h < 0) return -2;
        if (u == h) return 0;
        // 石(0)胜剪(1)，剪(1)胜布(2)，布(2)胜石(0)：差值模 3 为 2 即用户赢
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
