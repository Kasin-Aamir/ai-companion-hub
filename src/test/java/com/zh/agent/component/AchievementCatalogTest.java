package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * AchievementCatalog 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class AchievementCatalogTest {

    @Test
    @DisplayName("彩虹屁关键词命中")
    void praiseHit() {
        assertTrue(AchievementCatalog.isPraise("你今天真好看"));
        assertTrue(AchievementCatalog.isPraise("最爱幽幽了"));
        assertTrue(AchievementCatalog.isPraise("夸夸你"));
        assertTrue(AchievementCatalog.isPraise("抱抱"));
        assertTrue(AchievementCatalog.isPraise("你真厉害！"));
    }

    @Test
    @DisplayName("普通消息不算彩虹屁")
    void praiseMiss() {
        assertFalse(AchievementCatalog.isPraise("帮我查下天气"));
        assertFalse(AchievementCatalog.isPraise("明早八点叫我起床"));
        assertFalse(AchievementCatalog.isPraise(""));
        assertFalse(AchievementCatalog.isPraise(null));
    }

    @Test
    @DisplayName("目录完整性：code 唯一、字段非空、可反查")
    void catalogIntegrity() {
        long distinct = AchievementCatalog.ACHIEVEMENTS.stream().map(a -> a.code()).distinct().count();
        assertEquals(AchievementCatalog.ACHIEVEMENTS.size(), distinct);
        for (var a : AchievementCatalog.ACHIEVEMENTS) {
            assertNotNull(AchievementCatalog.achievementOf(a.code()));
            assertFalse(a.title().isBlank());
            assertFalse(a.desc().isBlank());
            assertTrue(a.threshold() > 0);
        }
        for (var t : AchievementCatalog.TASKS) {
            assertNotNull(AchievementCatalog.taskOf(t.code()));
            assertTrue(t.target() > 0);
        }
    }

    @Test
    @DisplayName("反查不存在的 code 返回 null")
    void lookupMiss() {
        assertNull(AchievementCatalog.achievementOf("nope"));
        assertNull(AchievementCatalog.taskOf("nope"));
    }
}
