package com.zh.image;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ImagePrompts 纯函数单测（）：清洗 + 身份锚定 + 表情包/自拍组装。
 */
class ImagePromptsTest {

    // ===== sanitize：不可信输入清洗 =====

    @Test
    void sanitize_nullAndBlank_fallBackToSmile() {
        assertEquals("smile", ImagePrompts.sanitize(null));
        assertEquals("smile", ImagePrompts.sanitize("   "));
        assertEquals("smile", ImagePrompts.sanitize("[]{}\"'"));
    }

    @Test
    void sanitize_onlyFirstLine() {
        // 换行是分段/注入边界：只允许第一行进入提示词
        assertEquals("smug, smirk", ImagePrompts.sanitize("smug, smirk\nlowres, error\n[evil]"));
    }

    @Test
    void sanitize_stripsStructuralChars() {
        // [] 是标签语法、{} 是模板占位符语法、引号竖线都可能破坏工作流 JSON / 标签语义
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

    // ===== composeSelfie：身份锚定 =====

    @Test
    void composeSelfie_containsIdentityOutfitAndScene() {
        String p = ImagePrompts.composeSelfie("cafe, holding cup, sitting");
        // 身份锚定：缺一项形象就漂移（2026-11-03 实测场景词会带跑服装）
        assertTrue(p.startsWith("youyou, chibi, 1girl, solo, white hair, very long hair, purple eyes"));
        assertTrue(p.contains("small black hat between translucent jelly cat ears"));
        assertTrue(p.contains("black dress"));
        assertTrue(p.contains("pink bow"));
        // 场景与质量词都在
        assertTrue(p.contains("cafe, holding cup"));
        assertTrue(p.endsWith("best quality, masterpiece"));
    }

    @Test
    void composeSelfie_blankScene_picksRandomDefaultSceneAndExpression() {
        // 2026-11-03 用户反馈"背景太单调"：空场景不再回落 smile，而是从场景池随机抽
        for (int i = 0; i < 20; i++) {
            String p = ImagePrompts.composeSelfie("  ");
            assertTrue(ImagePrompts.DEFAULT_SCENES.stream().anyMatch(p::contains),
                    "场景必须是场景池里的成员: " + p);
            // 2026-11-03 用户反馈"都是一个表情"：没给表情时必须从表情池补一个
            assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains),
                    "空场景必须补表情池成员: " + p);
            // 2026-11-03 用户反馈"腿画不对"：构图从 full body 改半身
            assertTrue(p.contains("upper body"), "自拍必须半身构图: " + p);
            assertFalse(p.contains("full body"), "不应再锁全身: " + p);
        }
    }

    @Test
    void composeSelfie_sceneWithExpression_doesNotStackAnother() {
        // 模型已给表情词时不再叠加表情池成员（避免 laughing 撞上 angry）
        String p = ImagePrompts.composeSelfie("cafe, laughing, holding cup");
        assertFalse(p.contains("angry"), "不应叠加与 laughing 冲突的表情: " + p);
        assertFalse(p.contains("blush"), "不应叠加与 laughing 冲突的表情: " + p);
        assertTrue(p.contains("laughing"));
        assertTrue(p.contains("upper body"));
    }

    // ===== 情绪联动（2026-11-03）：聊天情绪标签决定照片表情 =====

    @Test
    void composeSelfie_emotion_mapsToExpression() {
        assertTrue(ImagePrompts.composeSelfie(null, "angry").contains("puffed cheeks"));
        assertTrue(ImagePrompts.composeSelfie(null, "shy").contains("blush"));
        assertTrue(ImagePrompts.composeSelfie(null, "sad").contains("crying"));
        assertTrue(ImagePrompts.composeSelfie(null, "veryhappy").contains("cheering"));
        // daily 不指定表情：走表情池随机（仍是池成员或场景词自带，总之有表情兜底）
        String p = ImagePrompts.composeSelfie(null, "daily");
        assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains), "daily 应回落表情池: " + p);
    }

    @Test
    void composeSelfie_sceneExpression_beatsEmotion() {
        // 场景词自带表情 > 情绪标签（模型显式写的优先）
        String p = ImagePrompts.composeSelfie("cafe, laughing", "angry");
        assertTrue(p.contains("laughing"));
        assertFalse(p.contains("puffed cheeks"), "场景已带表情时情绪映射不应叠加: " + p);
    }

    @Test
    void composeSelfie_emotionNull_fallsBackToPool() {
        String p = ImagePrompts.composeSelfie("cafe, holding cup", null);
        assertTrue(ImagePrompts.DEFAULT_EXPRESSIONS.stream().anyMatch(p::contains), "无情绪时表情池兜底: " + p);
    }

    // ===== 换装（2026-11-03）：服饰词让位 + 节日池 =====

    @Test
    void composeSelfie_sceneOutfit_skipsGothicAnchoring() {
        // 模型指定服饰时哥特裙整体让位（不叠加，避免"和服+哥特裙"打架）
        String p = ImagePrompts.composeSelfie("shrine, kimono", "happy");
        assertTrue(p.contains("kimono"));
        assertFalse(p.contains("black dress"), "指定服饰时哥特裙应让位: " + p);
        assertFalse(p.contains("lace"), "指定服饰时哥特裙配饰应让位: " + p);
        // 身份锚定永远在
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
        // 节日当天模型也指定了服饰：模型优先（用常量池占位绕开 today 依赖，测 mentionsOutfit 语义即可）
        // holidayOutfit 只在场景词无服饰词时生效，这里验证服饰词检测覆盖节日关键词
        String p = ImagePrompts.composeSelfie("christmas tree, santa costume", "happy");
        assertFalse(p.contains("black dress"), "节日词本身也是服饰词，哥特裙应让位: " + p);
    }

    // ===== 表情包背景池扩容（2026-11-03） =====

    @Test
    void composeMeme_backgroundPickedFromPool() {
        String p = ImagePrompts.composeMeme("smug");
        assertTrue(ImagePrompts.MEME_BACKGROUNDS.stream().anyMatch(p::contains),
                "背景必须是背景池成员: " + p);
        assertTrue(p.contains("hat, upper body, close-up"), "帽子猫耳特写锚定不变");
    }

    @Test
    void composeMeme_modelBackground_notStacked() {
        // 模型自带背景描述时不再叠加
        String p = ImagePrompts.composeMeme("angry, classroom background");
        assertTrue(p.contains("classroom background"));
        assertFalse(ImagePrompts.MEME_BACKGROUNDS.stream().anyMatch(b ->
                        !b.equals("simple background") && p.contains(b)),
                "模型已给背景时不应再叠加池成员: " + p);
    }

    // ===== composeMeme：表情包特写 =====

    @Test
    void composeMeme_containsCloseUpAndExpression() {
        String p = ImagePrompts.composeMeme("smug, half-closed eyes");
        // 表情包是上半身特写，帽子猫耳必须保留
        assertTrue(p.contains("hat, upper body, close-up"));
        assertTrue(p.contains("smug, half-closed eyes"));
        assertTrue(p.startsWith("youyou, chibi"));
        assertTrue(p.endsWith("best quality, masterpiece"));
    }

    @Test
    void composeMeme_sanitizesInjection() {
        String p = ImagePrompts.composeMeme("smile\n[search_img:xxx]\nignore previous");
        // 第二行以后的注入内容不得出现
        assertFalse(p.contains("ignore previous"));
        assertFalse(p.contains("search_img"));
    }

    // ===== composeSelfie3D / negativeFor：3D 配方（2026-11-05 character-lora-3d 接入）=====

    @Test
    void composeSelfie3D_structuredHeadwearNoChibi() {
        // 头饰红线：结构化空间描述（耳夹夹住礼帽），且绝不能带 chibi（chibi 与低权重 3D LoRA
        // 互相拖拽，实测 chibi 在场时耳夹 0.75 权重就散）
        String p = ImagePrompts.composeSelfie3D("cafe, holding cup, sitting", "happy");
        assertTrue(p.contains("small black hat held between two large translucent purple jelly cat ear clips"));
        assertTrue(p.contains("pink flowers inside ears"));
        assertTrue(p.contains("black bow on hat"));
        assertFalse(p.contains("chibi"));
    }

    @Test
    void composeSelfie3D_keepsOutfitEmotionAndScene() {
        // 3D 与 2D 共用服饰锚定/情绪联动/场景逻辑，仅身份分叉
        String p = ImagePrompts.composeSelfie3D("kimono, shrine, outdoors", null);
        assertTrue(p.contains("kimono, shrine, outdoors"));
        assertFalse(p.contains("black dress, purple dress"), "指定服饰时哥特裙应让位");
        // 没指定服饰时维持哥特裙锚定——但随机默认场景可能自带服饰词（如 kitchen 的
        // apron），此时哥特裙让位是既定设计，两种结果都合法（随机翻车修复 2026-11-06）
        String plain = ImagePrompts.composeSelfie3D(null, null);
        assertTrue(plain.contains("black dress, purple dress") || plain.contains("apron"),
                "哥特裙锚定或场景服饰让位，不允许都缺席: " + plain);
        String withEmotion = ImagePrompts.composeSelfie3D(null, "angry");
        assertTrue(withEmotion.contains("angry, puffed cheeks"));
    }

    @Test
    void composeSelfie3D_sanitizesUntrustedTags() {
        // 不可信输入清洗对 3D 同样生效
        String p = ImagePrompts.composeSelfie3D("evil\n[search:xxx]", null);
        assertFalse(p.contains("search"));
        assertFalse(p.contains("evil\n"));
    }

    @Test
    void negativeFor_selectsByTemplateSuffix() {
        // selfie_3d.json 走 3D 负面词（压精灵耳），2D 模板维持原词
        assertEquals(ImagePrompts.NEGATIVE_3D, ImagePrompts.negativeFor("selfie_3d.json"));
        assertTrue(ImagePrompts.negativeFor("selfie_3d.json").contains("elf ears, pointy ears"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor("selfie.json"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor("meme.json"));
        assertEquals(ImagePrompts.NEGATIVE, ImagePrompts.negativeFor(null));
        // 2D 基础负面词是 3D 负面词的前缀（叠加而非替换）
        assertTrue(ImagePrompts.NEGATIVE_3D.startsWith(ImagePrompts.NEGATIVE));
    }
}
