package com.zh.agent.component;

import org.junit.jupiter.api.Test;

import java.util.Random;
import java.util.Set;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 小游戏纯函数单测（铁律⑤）：随机源注入固定种子，判定逻辑穷举。
 */
class FunGamesTest {

    @Test
    void 骰子取值范围与默认面数() {
        Random r = new Random(42);
        for (int i = 0; i < 200; i++) {
            int v = FunGames.rollDice(r, 6);
            assertTrue(v >= 1 && v <= 6);
        }
        // sides<2 回落 d6；sides>100 封顶 d100
        for (int i = 0; i < 100; i++) {
            assertTrue(FunGames.rollDice(r, 0) >= 1 && FunGames.rollDice(r, 0) <= 6);
            assertTrue(FunGames.rollDice(r, 999) <= 100);
        }
    }

    @Test
    void 骰子覆盖全部点数() {
        Set<Integer> seen = new HashSet<>();
        Random r = new Random(7);
        for (int i = 0; i < 500; i++) seen.add(FunGames.rollDice(r, 6));
        assertEquals(Set.of(1, 2, 3, 4, 5, 6), seen);
    }

    @Test
    void 猜拳判定穷举() {
        // 石(0)胜剪(1)，剪(1)胜布(2)，布(2)胜石(0)
        assertEquals(1, FunGames.rpsJudge("石头", "剪刀"));
        assertEquals(1, FunGames.rpsJudge("剪刀", "布"));
        assertEquals(1, FunGames.rpsJudge("布", "石头"));
        assertEquals(-1, FunGames.rpsJudge("石头", "布"));
        assertEquals(-1, FunGames.rpsJudge("剪刀", "石头"));
        assertEquals(-1, FunGames.rpsJudge("布", "剪刀"));
        for (String hand : FunGames.RPS) {
            assertEquals(0, FunGames.rpsJudge(hand, hand));
        }
        assertEquals(-2, FunGames.rpsJudge(null, "石头"));
        assertEquals(-2, FunGames.rpsJudge("出王炸", "石头"));
    }

    @Test
    void 她的拳覆盖三种且恒合法() {
        Set<String> seen = new HashSet<>();
        Random r = new Random(123);
        for (int i = 0; i < 200; i++) {
            String hand = FunGames.rpsHand(r);
            assertTrue(hand.equals("石头") || hand.equals("剪刀") || hand.equals("布"));
            seen.add(hand);
        }
        assertEquals(Set.of("石头", "剪刀", "布"), seen);
    }

    @Test
    void 硬币只有正反面且都会出现() {
        Set<String> seen = new HashSet<>();
        Random r = new Random(9);
        for (int i = 0; i < 100; i++) seen.add(FunGames.flipCoin(r));
        assertEquals(Set.of("正面", "反面"), seen);
    }

    @Test
    void 拆选项各分隔符与触发词剥离() {
        assertEquals(java.util.List.of("奶茶", "咖啡"), FunGames.splitOptions("帮我选奶茶还是咖啡"));
        assertEquals(java.util.List.of("火锅", "烤肉"), FunGames.splitOptions("火锅或者烤肉，选哪个？"));
        assertEquals(java.util.List.of("A", "B", "C"), FunGames.splitOptions("选择困难：A、B、C"));
        assertEquals(java.util.List.of("去", "不去"), FunGames.splitOptions("到底是去 vs 不去"));
        assertEquals(java.util.List.of("出门", "睡觉"), FunGames.splitOptions("好纠结，出门，还是睡觉！"));
    }

    @Test
    void 拆不出两个选项返回空() {
        assertEquals(java.util.List.of(), FunGames.splitOptions(null));
        assertEquals(java.util.List.of(), FunGames.splitOptions("帮我选"));
        assertEquals(java.util.List.of(), FunGames.splitOptions("选哪个？就一个奶茶"));
        assertEquals(java.util.List.of(), FunGames.splitOptions("   "));
    }

    @Test
    void choose从选项里挑() {
        java.util.List<String> options = java.util.List.of("X", "Y");
        Random r = new Random(1);
        for (int i = 0; i < 50; i++) {
            assertTrue(options.contains(FunGames.choose(options, r)));
        }
    }
}
