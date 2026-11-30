package com.zh.agent.component;

import com.zh.agent.component.WordCloud.Word;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 词云纯函数单测（铁律⑤）：分词/停用字/排序稳定性/降级。
 */
class WordCloudTest {

    @Test
    void 素材太少降级为空榜() {
        assertEquals(List.of(), WordCloud.topWords(null, 10));
        assertEquals(List.of(), WordCloud.topWords(Arrays.asList("", "  "), 10));
        assertEquals(List.of(), WordCloud.topWords(Arrays.asList("今天天气不错", "好想吃火锅"), 10));
    }

    @Test
    void 拉丁词整取且大小写归一() {
        List<Word> top = WordCloud.topWords(Arrays.asList(
                "gg", "GG", "gg 打得好", "打完 gg", "再来一把 gg"), 5);
        assertEquals("gg", top.get(0).text());
        // 5 行素材行行都有 gg（GG 归一计数）→ 5；原期望 4 是数漏了一行（并行会话 2026-11-06 06:25 代修）
        assertEquals(5L, top.get(0).count());
    }

    @Test
    void 汉字二元组计数且停用字被滤() {
        List<Word> top = WordCloud.topWords(Arrays.asList(
                "今晚吃火锅", "明天还想吃火锅", "火锅 yyds", "约饭吃火锅不", "一起去吃火锅呀"), 5);
        // 「火锅」出现 5 次；「吃饭/想去」等含停用字的二元组不应上榜
        assertTrue(top.get(0).text().equals("火锅"), top.toString());
        assertTrue(top.stream().noneMatch(w -> w.text().contains("不") || w.text().contains("呀")), top.toString());
    }

    @Test
    void 排序稳定次数降序同数字典序() {
        List<Word> top = WordCloud.topWords(Arrays.asList(
                "苹果", "苹果", "苹果", "香蕉", "香蕉", "香蕉", "樱桃"), 5);
        // 苹果×3 香蕉×3 并列 → 码点字典序 苹果(82F9) 在 香蕉(9999) 前
        assertEquals("苹果", top.get(0).text());
        assertEquals(3L, top.get(0).count());
        assertEquals("香蕉", top.get(1).text());
        for (int i = 1; i < top.size(); i++) {
            assertTrue(top.get(i - 1).count() >= top.get(i).count());
        }
    }

    @Test
    void 系统注入消息不入榜() {
        List<Word> top = WordCloud.topWords(Arrays.asList(
                "（系统提示：对方戳了戳你的头像，请针对这个动作给出反应）",
                "（系统提示：主人温柔地摸了摸你的头）",
                "[CQ:image,file=abc]",
                "今晚吃火锅", "明天还想吃火锅", "火锅 yyds", "约饭吃火锅不"), 5);
        assertTrue(top.get(0).text().equals("火锅"), top.toString());
        assertTrue(top.stream().noneMatch(w -> w.text().contains("系统") || w.text().contains("提示")), top.toString());
        assertTrue(!WordCloud.isReal("（系统提示：xx"));
        assertTrue(WordCloud.isReal("（电话中）不要啊"));
    }

    @Test
    void topNclamp与上限() {
        StringBuilder sb = new StringBuilder();
        List<String> samples = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            samples.add("甲乙丙丁戊己庚辛壬癸子丑寅卯");
        }
        List<Word> top = WordCloud.topWords(samples, 999);
        assertTrue(top.size() <= 20);
        List<Word> top1 = WordCloud.topWords(samples, 0);
        assertEquals(1, top1.size());
    }
}
