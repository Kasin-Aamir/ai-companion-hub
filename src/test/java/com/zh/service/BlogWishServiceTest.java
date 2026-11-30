package com.zh.service;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** BlogWishService 纯逻辑单测（昵称/内容/颜色/分页清洗，铁律⑤；纯函数不起容器） */
class BlogWishServiceTest {

    /* ==================== sanitizeNickname ==================== */

    @Test
    @DisplayName("昵称：空白/null 兜匿名，压内部空白，超长截断补 …")
    void nicknameSanitized() {
        assertEquals(BlogWishService.NICKNAME_ANONYMOUS, BlogWishService.sanitizeNickname(null));
        assertEquals(BlogWishService.NICKNAME_ANONYMOUS, BlogWishService.sanitizeNickname("   "));
        assertEquals("阿 屿", BlogWishService.sanitizeNickname(" 阿   屿 "));
        String longName = "名".repeat(50);
        String cut = BlogWishService.sanitizeNickname(longName + "超出部分");
        assertEquals(BlogWishService.NICKNAME_MAX + 1, cut.length());
        assertTrue(cut.endsWith("…"));
    }

    /* ==================== sanitizeContent ==================== */

    @Test
    @DisplayName("内容：空白/超 200 字不合法返回 null，合法项压空白")
    void contentSanitized() {
        assertNull(BlogWishService.sanitizeContent(null));
        assertNull(BlogWishService.sanitizeContent("   "));
        assertNull(BlogWishService.sanitizeContent("愿".repeat(201)));
        assertEquals("世界 和平", BlogWishService.sanitizeContent("  世界   和平 \n"));
        assertNotNull(BlogWishService.sanitizeContent("愿".repeat(200)));
    }

    /* ==================== sanitizeColor ==================== */

    @Test
    @DisplayName("颜色：白名单校验，非法/大小写混合回退默认 pink")
    void colorWhitelisted() {
        assertEquals("blue", BlogWishService.sanitizeColor("blue"));
        assertEquals("mint", BlogWishService.sanitizeColor("MINT"));
        assertEquals("pink", BlogWishService.sanitizeColor("red"));
        assertEquals("pink", BlogWishService.sanitizeColor(null));
        assertEquals("pink", BlogWishService.sanitizeColor(""));
        assertEquals("lavender", BlogWishService.sanitizeColor(" Lavender "));
    }

    /* ==================== sanitizePage ==================== */

    @Test
    @DisplayName("分页：page ≥1，size 收敛到 1~100")
    void pageClamped() {
        int[] a = BlogWishService.sanitizePage(3, 30);
        assertEquals(3, a[0]);
        assertEquals(30, a[1]);

        int[] b = BlogWishService.sanitizePage(-5, 999);
        assertEquals(1, b[0]);
        assertEquals(BlogWishService.PAGE_SIZE_MAX, b[1]);

        int[] c = BlogWishService.sanitizePage(1, 0);
        assertEquals(1, c[0]);
        assertEquals(1, c[1]);
    }
}
