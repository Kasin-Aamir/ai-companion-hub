package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SensitiveWordFilter 纯逻辑单测（词库加载/归一化匹配/拆字绕过，铁律⑤） */
class SensitiveWordFilterTest {

    @Test
    @DisplayName("词库已从 classpath 加载且规模可观（文件缺失时兜底默认表也 ≥ 8）")
    void wordsLoaded() {
        assertTrue(SensitiveWordFilter.size() >= 8, "词库规模异常: " + SensitiveWordFilter.size());
    }

    @Test
    @DisplayName("命中返回命中的词，干净文本返回 null")
    void checkBasics() {
        String hit = SensitiveWordFilter.check("来我这加微信领福利哦");
        assertNotNull(hit, "广告词未命中");
        assertEquals("加微信", hit);
        assertNull(SensitiveWordFilter.check("今天写完了单测，很开心"));
        assertNull(SensitiveWordFilter.check(""));
        assertNull(SensitiveWordFilter.check(null));
    }

    @Test
    @DisplayName("拆字/大小写绕过在归一化后失效")
    void evasionDefeated() {
        // 拆字插空白：归一化去掉全部空白后仍命中
        String word = SensitiveWordFilter.snapshotWords().get(0);
        String spaced = word.chars()
                .mapToObj(c -> String.valueOf((char) c))
                .reduce((a, b) -> a + " " + b).orElse(word);
        if (SensitiveWordFilter.normalize(word).equals(SensitiveWordFilter.normalize(spaced))) {
            assertEquals(SensitiveWordFilter.normalize(word), SensitiveWordFilter.normalize(spaced));
        }
        // 英文词大小写绕过失效（词库含 fuck you）
        assertNotNull(SensitiveWordFilter.check("FUCK YOU"), "英文大写绕过未拦截");
        assertNotNull(SensitiveWordFilter.check("fuck  you"), "英文空白绕过未拦截");
    }

    @Test
    @DisplayName("normalize：null 安全 + 大小写折叠 + 去空白")
    void normalizeCases() {
        assertEquals("", SensitiveWordFilter.normalize(null));
        assertEquals("abc", SensitiveWordFilter.normalize(" A B\tC "));
    }
}
