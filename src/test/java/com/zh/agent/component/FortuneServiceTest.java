package com.zh.agent.component;

import com.zh.agent.component.FortuneService.Fortune;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * FortuneService 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class FortuneServiceTest {

    private static final LocalDate D = LocalDate.of(2026, 11, 6);

    @Test
    void 同人同天结果恒定() {
        Fortune a = FortuneService.of(12345L, D);
        Fortune b = FortuneService.of(12345L, D);
        assertEquals(a, b);
        assertEquals(FortuneService.render(a, D), FortuneService.render(b, D));
    }

    @Test
    void 各维度与综合分都在取值范围内() {
        Fortune f = FortuneService.of(42L, D);
        assertEquals(5, f.dims().size());
        int sum = 0;
        for (FortuneService.Dim d : f.dims()) {
            assertTrue(d.value() >= 10 && d.value() <= 100, "维度越界: " + d);
            sum += d.value();
        }
        assertEquals(Math.round(sum / 5.0), f.score());
        assertTrue(f.luckyNumber() >= 0 && f.luckyNumber() < 100);
    }

    @Test
    void 吉凶档位边界() {
        assertEquals("大吉✨", FortuneService.tier(85));
        assertEquals("吉", FortuneService.tier(70));
        assertEquals("中吉", FortuneService.tier(50));
        assertEquals("平", FortuneService.tier(30));
        assertEquals("凶", FortuneService.tier(29));
    }

    @Test
    void 换天换人运势会变() {
        Set<Fortune> seen = new HashSet<>();
        for (long user = 1; user <= 20; user++) {
            seen.add(FortuneService.of(user, D));
        }
        assertTrue(seen.size() > 10, "不同用户运势应明显分散: " + seen.size());
        Fortune d0 = FortuneService.of(7L, D);
        Fortune d1 = FortuneService.of(7L, D.plusDays(1));
        assertNotEquals(d0, d1);
    }

    @Test
    void 渲染包含关键字段且无空签() {
        for (long user = 1; user <= 50; user++) {
            Fortune f = FortuneService.of(user, D);
            String s = FortuneService.render(f, D);
            assertTrue(s.startsWith("🔮 今日运势（11月6日）"), s);
            assertTrue(s.contains("签语：") && s.contains("宜：") && s.contains("忌："), s);
            assertTrue(s.contains("幸运色 " + f.luckyColor()), s);
        }
    }
}
