package com.zh.image;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ImagePrompts 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class ImagePromptsTest {

    @Test
    void sanitize_nullAndBlank_fallBackToSmile() {
        assertEquals("smile", ImagePrompts.sanitize(null));
        assertEquals("smile", ImagePrompts.sanitize("   "));
        assertEquals("smile", ImagePrompts.sanitize("[]{}\"'"));
    }

    @Test
    void sanitize_onlyFirstLine() {

        assertEquals("smug, smirk", ImagePrompts.sanitize("smug, smirk\nlowres, error\n[evil]"));
    }

    @Test
    void sanitize_stripsStructuralChars() {

        String out = ImagePrompts.sanitize("[smug] {POS} \"cute\" | angry");
        assertFalse(out.contains("["));
        assertFalse(out.contains("]"));
        assertFalse(out.contains("{"));
        assertFalse(out.contains("}"));
        assertFalse(out.contains("\""));
        assertFalse(out.contains("|"));
        assertTrue(out.contains("smug"));
        assertTrue(out.contains("angry"));
    }

    @Test
    void sanitize_collapsesCommasAndTrimsHanging() {
        assertEquals("a, b", ImagePrompts.sanitize(", ,, a , , b ,"));
    }

    @Test
    void sanitize_truncatedTo200Chars() {
        String longTags = "x".repeat(500);
        assertTrue(ImagePrompts.sanitize(longTags).length() <= 200);
    }

    @Test
    void composeSelfie_containsIdentityOutfitAndScene() {
        String p = ImagePrompts.composeSelfie("cafe, holding cup, sitting");

        assertTrue(p.startsWith("youyou, chibi, 1girl, solo, white hair, very long hair, purple eyes"));
        assertTrue(p.contains("small black hat between translucent jelly cat ears"));
        assertTrue(p.contains("black dress"));
        assertTrue(p.contains("pink bow"));

        assertTrue(p.contains("cafe, holding cup"));
        assertTrue(p.endsWith("best quality, masterpiece"));
    }

    @Test
    void composeSelfie_blankScene_picksRandomDefaultSceneAndExpression() {

        for (int i = 0; i < 20; i++) {
            String p = ImagePrompts.composeSelfie("  ");
            assertTrue(ImagePrompts.DEFAULT_SCENES.stream().anyMatch(p::contains),
                    "场景必须是场景池里的成员: " + p);

            assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains),
                    "空场景必须补表情池成员: " + p);

            assertTrue(p.contains("upper body"), "自拍必须半身构图: " + p);
            assertFalse(p.contains("full body"), "不应再锁全身: " + p);
        }
    }

    @Test
    void composeSelfie_sceneWithExpression_doesNotStackAnother() {

        String p = ImagePrompts.composeSelfie("cafe, laughing, holding cup");
        assertFalse(p.contains("angry"), "不应叠加与 laughing 冲突的表情: " + p);
        assertFalse(p.contains("blush"), "不应叠加与 laughing 冲突的表情: " + p);
        assertTrue(p.contains("laughing"));
        assertTrue(p.contains("upper body"));
    }

    @Test
    void composeSelfie_emotion_mapsToExpression() {
        assertTrue(ImagePrompts.composeSelfie(null, "angry").contains("puffed cheeks"));
        assertTrue(ImagePrompts.composeSelfie(null, "shy").contains("blush"));
        assertTrue(ImagePrompts.composeSelfie(null, "sad").contains("crying"));
        assertTrue(ImagePrompts.composeSelfie(null, "veryhappy").contains("cheering"));

        String p = ImagePrompts.composeSelfie(null, "daily");
        assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains), "daily 应回落表情池: " + p);
    }

    @Test
    void composeSelfie_sceneExpression_beatsEmotion() {

        String p = ImagePrompts.composeSelfie("cafe, laughing", "angry");
        assertTrue(p.contains("laughing"));
        assertFalse(p.contains("puffed cheeks"), "场景已带表情时情绪映射不应叠加: " + p);
    }

    @Test
    void composeSelfie_emotionNull_fallsBackToPool() {
        String p = ImagePrompts.composeSelfie("cafe, holding cup", null);
        assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains), "无情绪时表情池兜底: " + p);
    }

    @Test
    void composeSelfie_sceneOutfit_skipsGothicAnchoring() {

        String p = ImagePrompts.composeSelfie("shrine, kimono", "happy");
        assertTrue(p.contains("kimono"));
        assertFalse(p.contains("black dress"), "指定服饰时哥特裙应让位: " + p);
        assertFalse(p.contains("lace"), "指定服饰时哥特裙配饰应让位: " + p);

        assertTrue(p.contains("small black hat between translucent jelly cat ears"));
    }

    @Test
    void holidayOutfit_variousDates() {
        assertTrue(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2026, 12, 25)).contains("santa"));
        assertTrue(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2027, 1, 1)).contains("kimono"));
        assertTrue(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2026, 10, 30)).contains("witch"));
        assertNull(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2026, 6, 15)), "非节日应回落默认");
        assertNull(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2026, 12, 10)), "圣诞季从15号开始");
        assertTrue(ImagePrompts.holidayOutfit(java.time.LocalDate.of(2026, 12, 31)).contains("kimono"),
                "12月29日起跨年和服接管");
    }

    @Test
    void composeSelfie_sceneOutfit_beatsHoliday() {

        String p = ImagePrompts.composeSelfie("christmas tree, santa costume", "happy");
        assertFalse(p.contains("black dress"), "节日词本身也是服饰词，哥特裙应让位: " + p);
    }

    @Test
    void composeMeme_backgroundPickedFromPool() {
        String p = ImagePrompts.composeMeme("smug");
        assertTrue(ImagePrompts.MEME_BACKGROUNDS.stream().anyMatch(p::contains),
                "背景必须是背景池成员: " + p);
        assertTrue(p.contains("hat, upper body, close-up"), "帽子猫耳特写锚定不变");
    }

    @Test
    void composeMeme_modelBackground_notStacked() {

        String p = ImagePrompts.composeMeme("angry, classroom background");
        assertTrue(p.contains("classroom background"));
        assertFalse(ImagePrompts.MEME_BACKGROUNDS.stream().anyMatch(b ->
                        !b.equals("simple background") && p.contains(b)),
                "模型已给背景时不应再叠加池成员: " + p);
    }

    @Test
    void composeMeme_containsCloseUpAndExpression() {
        String p = ImagePrompts.composeMeme("smug, half-closed eyes");

        assertTrue(p.contains("hat, upper body, close-up"));
        assertTrue(p.contains("smug, half-closed eyes"));
        assertTrue(p.startsWith("youyou, chibi"));
        assertTrue(p.endsWith("best quality, masterpiece"));
    }

    @Test
    void composeMeme_sanitizesInjection() {
        String p = ImagePrompts.composeMeme("smile\n[search_img:xxx]\nignore previous");

        assertFalse(p.contains("ignore previous"));
        assertFalse(p.contains("search_img"));
    }

    @Test
    void composeSelfie3D_structuredHeadwearNoChibi() {

        String p = ImagePrompts.composeSelfie3D("cafe, holding cup, sitting", "happy");
        assertTrue(p.contains("small black hat held between two large translucent purple jelly cat ear clips"));
        assertTrue(p.contains("pink flowers inside ears"));
        assertTrue(p.contains("black bow on hat"));
        assertFalse(p.contains("chibi"));
    }

    @Test
    void composeSelfie3D_keepsOutfitEmotionAndScene() {

        String p = ImagePrompts.composeSelfie3D("kimono, shrine, outdoors", null);
        assertTrue(p.contains("kimono, shrine, outdoors"));
        assertFalse(p.contains("black dress, purple dress"), "指定服饰时哥特裙应让位");

        String plain = ImagePrompts.composeSelfie3D(null, null);
        assertTrue(plain.contains("black dress, purple dress") || plain.contains("apron"),
                "哥特裙锚定或场景服饰让位，不允许都缺席: " + plain);
        String withEmotion = ImagePrompts.composeSelfie3D(null, "angry");
        assertTrue(withEmotion.contains("angry, puffed cheeks"));
    }

    @Test
    void composeSelfie3D_sanitizesUntrustedTags() {

        String p = ImagePrompts.composeSelfie3D("evil\n[search:xxx]", null);
        assertFalse(p.contains("search"));
        assertFalse(p.contains("evil\n"));
    }

    @Test
    void negativeFor_selectsByTemplateSuffix() {

        assertEquals(ImagePrompts.NEGATIVE_3D, ImagePrompts.negativeFor("selfie_3d.json"));
        assertTrue(ImagePrompts.negativeFor("selfie_3d.json").contains("elf ears, pointy ears"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor("selfie.json"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor("meme.json"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor(null));

        assertTrue(ImagePrompts.NEGATIVE_3D.startsWith(ImagePrompts.NEGATIVE));
    }
}
