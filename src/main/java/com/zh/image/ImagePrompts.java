package com.zh.image;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 生图提示词组装（PLAN §14，纯函数无状态——铁律⑤必配单测）。
 * <p>
 * 模型在 [img:selfie:场景] / [meme:表情] 标签里给出的描述是<b>不可信输入</b>：
 * 可能带引号/大括号/换行，甚至试图注入额外标签。这里统一清洗后，
 * 拼上「身份锚定标签」再交给工作流模板 —— 场景词再花哨，幽幽也必须还是幽幽
 * （2026-11-03 实测：不锚定身份时场景词会把标志性哥特裙带跑偏）。
 */
public final class ImagePrompts {

    private ImagePrompts() {
    }

    /**
     * 身份锚定 + 画风质量词：任何一张图的提示词都以这些打底。
     * 与 youyou_v1 LoRA 训练集打标一一对应，缺一项形象就可能漂移。
     */
    static final String IDENTITY =
            "youyou, chibi, 1girl, solo, white hair, very long hair, purple eyes, "
                    + "small black hat between translucent jelly cat ears, pink flowers inside ears";

    /** 服饰锚定（标志性哥特萝莉装：黑外套 + 粉蝴蝶结 + 紫裙 + 金腰带 + 蕾丝） */
    static final String OUTFIT =
            "black dress, purple dress, pink bow, belt, lace";

    /** 画风/质量收尾词 */
    static final String QUALITY = "best quality, masterpiece";

    /** 负面提示词（工作流模板里 {{NEG}} 的默认值） */
    public static final String NEGATIVE =
            "lowres, bad anatomy, bad hands, extra digits, worst quality, low quality, "
                    + "jpeg artifacts, signature, watermark, blurry, text, error";

    /**
     * 3D 自拍身份锚定（2026-11-05 youyou_3d LoRA 配方）：
     * ① 去掉 chibi——chibi 是 2D Q 版词，3D 半 Q 配方下与 LoRA 互相拖拽（实测 chibi 在场时
     *    耳夹结构在 0.75 权重就散，去掉后 0.7 稳定）；② 头饰改为结构化空间描述
     *    「耳夹夹住礼帽」，与 v3 训练标注同款句式；③ 加黑色蝴蝶结（v2 数据集图全带）。
     */
    static final String IDENTITY_3D =
            "youyou, 1girl, solo, white hair, very long hair, purple eyes, "
                    + "small black hat held between two large translucent purple jelly cat ear clips, "
                    + "pink flowers inside ears, black bow on hat";

    /** 3D 负面词：2D 基础负面 + 压精灵耳（anything-v5 底模在侧构图必渗精灵耳尖，实测有效）+ 压 chibi */
    public static final String NEGATIVE_3D =
            NEGATIVE + ", elf ears, pointy ears, long ears, chibi";

    /** 标签里允许出现的最大长度（danbooru 风格短语够用，防注入长文） */
    private static final int MAX_TAGS_LEN = 200;

    /**
     * 情绪联动（2026-11-03 用户确认）：聊天情绪标签 [happy]/[angry]/... 直接决定照片表情。
     * 取值与 {@code ReplyTagParser.EMOTIONS} 白名单一一对应；daily 不指定（走表情池随机）。
     */
    static final Map<String, String> EMOTION_EXPRESSIONS = Map.of(
            "happy", "smile, open mouth, :d",
            "veryhappy", "laughing, :d, arms up, cheering",
            "angry", "angry, puffed cheeks",
            "sad", "crying, tears, teary-eyed",
            "shy", "blush, shy, looking away",
            "confused", "confused, tilted head"
    );

    /**
     * 场景词里出现这些服饰关键词时认为模型指定了换装：跳过哥特裙锚定（2026-11-03 实测
     * 换装可行——身份锚定在，服饰词随便换；不检测就会「指定和服还渗回哥特裙」）。
     */
    private static final List<String> OUTFIT_KEYWORDS = List.of(
            "uniform", "hoodie", "kimono", "yukata", "hanfu", "coat", "jacket",
            "sweater", "sailor", "serafuku", "costume", "swimsuit", "shirt",
            "apron", "pajamas", "witch", "santa", "christmas", "dress", "skirt",
            "clothes", "outfit", "overalls", "gown"
    );

    /**
     * 节日自动换装池（2026-11-03 用户确认）：标签没指定服饰时按日期换装，平时哥特裙。
     * 只挑实测/低风险款；头饰不参与节日（果冻耳夹帽是身份锚点，用户最在意，绝不换）。
     *
     * @return 节日服饰词；非节日返回 null（用默认哥特裙）
     */
    static String holidayOutfit(LocalDate date) {
        int m = date.getMonthValue();
        int d = date.getDayOfMonth();
        if (m == 10 && d >= 24 && d <= 31) {
            return "witch, halloween costume";          // 万圣节
        }
        if (m == 12 && d >= 15 && d <= 28) {
            return "santa costume, christmas";          // 圣诞季（29号起让位跨年和服）
        }
        if ((m == 12 && d >= 29) || (m == 1 && d <= 3)) {
            return "kimono, japanese clothes";          // 跨年/新年和服（实测最优款）
        }
        return null;
    }

    /**
     * 表情包背景池（2026-11-03 用户确认扩容）：斗图背景不再永远一个灰白底。
     * 只收 danbooru 高频简单背景，不抢主体戏。
     */
    static final List<String> MEME_BACKGROUNDS = List.of(
            "simple background",
            "simple white background",
            "simple pink background",
            "simple purple background",
            "simple grey background",
            "pastel background"
    );

    /** 粗判场景词里是否已带背景描述（带过就不叠加） */
    private static boolean mentionsBackground(String tags) {
        return tags.contains("background") || tags.contains("indoors")
                || tags.contains("outdoors") || tags.contains("scenery");
    }

    /** 粗判场景词里是否已指定服饰（服饰词优先于节日池和默认哥特裙） */
    private static boolean mentionsOutfit(String lower) {
        return OUTFIT_KEYWORDS.stream().anyMatch(lower::contains);
    }

    /**
     * 自拍默认表情池（2026-11-03 用户反馈"都是一个表情"）：模型没给表情词时随机抽一个。
     * 只收 ComfyUI 实测生效项——复杂手势（挥手/比✌/抱臂/wink）anything-v5 基本忽略，不浪费提示词。
     */
    static final List<String> DEFAULT_EXPRESSIONS = List.of(
            "smile, open mouth, :d",
            "laughing, :d, arms up, cheering",
            "blush, shy, looking away",
            "angry, puffed cheeks",
            "holding cake, eating, food",
            "smug, smirk"
    );

    /** 粗判场景词里是否已带表情（带过就不叠加，避免 laughing 撞上 angry 打架） */
    private static final List<String> EXPRESSION_KEYWORDS = List.of(
            "smile", "laugh", "angry", "blush", "cry", "smug", "wink", "puffed",
            ":d", ":3", "eating", "shy", "happy", "grin", "smirk"
    );

    /**
     * 自拍默认场景池（2026-11-03 用户反馈"背景太单调"）：模型没给场景时随机抽一个，
     * 不再回落光秃秃的白底。danbooru 风格短语，与服饰锚定不冲突。
     */
    static final List<String> DEFAULT_SCENES = List.of(
            "cozy bedroom, on bed, pillow, indoors",
            "cafe, holding cup, sitting, indoors",
            "park, outdoors, day, tree, sunlight",
            "desk with computer, indoors, night, screen light",
            "shopping street, outdoors, day",
            "kitchen, apron, indoors",
            "arcade, neon light, indoors",
            "balcony, railing, sunset, outdoors"
    );

    /**
     * 自拍：身份锚定 + 服饰（可换装）+ 半身构图 + 表情/动作 + 模型给的场景 + 质量词。
     *
     * @param sceneTags 模型给的场景/表情/服饰描述（danbooru 风格英文短语），可为空
     */
    public static String composeSelfie(String sceneTags) {
        return composeSelfie(sceneTags, null);
    }

    /**
     * 自拍（情绪联动版，2026-11-03）：聊天情绪标签直接决定照片表情。
     * 优先级：场景词自带表情 &gt; 情绪标签映射 &gt; 表情池随机。
     *
     * @param sceneTags 模型给的场景/表情/服饰描述，可为空
     * @param emotion   聊天情绪标签（happy/angry/.../daily），可为 null（旧调用方/无情绪）
     */
    public static String composeSelfie(String sceneTags, String emotion) {
        return composeSelfieWith(IDENTITY, sceneTags, emotion);
    }

    /**
     * 3D 自拍组装（2026-11-05）：与 2D 同一套场景/服饰/表情逻辑，仅身份锚定换成
     * {@link #IDENTITY_3D}（去 chibi + 结构化头饰）。配套 selfie_3d.json 模板
     * （youyou_3d LoRA @0.7）与 {@link #NEGATIVE_3D}（经 {@link #negativeFor} 按模板名注入）。
     *
     * @param sceneTags 模型给的场景/表情/服饰描述，可为空
     * @param emotion   聊天情绪标签，可为 null
     */
    public static String composeSelfie3D(String sceneTags, String emotion) {
        return composeSelfieWith(IDENTITY_3D, sceneTags, emotion);
    }

    /**
     * 按模板名选负面词（纯函数）：模板名带 {@code _3d} 用 {@link #NEGATIVE_3D}，否则 {@link #NEGATIVE}。
     * 供 {@code ImageGenClient.renderTemplate} 注入 {{NEG}}。
     */
    public static String negativeFor(String templateName) {
        return templateName != null && templateName.contains("_3d") ? NEGATIVE_3D : NEGATIVE;
    }

    /** 自拍组装本体（2D/3D 共用）：identity 是唯一分叉点 */
    private static String composeSelfieWith(String identity, String sceneTags, String emotion) {
        // upper body 半身构图（2026-11-03 用户反馈：full body 下 chibi 腿画不对，改半身藏拙）
        String scene = sanitize(sceneTags);
        if ("smile".equals(scene)) {
            // 模型没给场景：随机抽默认场景，避免白底单调（背景随机性交给调用方 seed）
            scene = DEFAULT_SCENES.get(java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(DEFAULT_SCENES.size()));
        }
        // 服饰优先级：场景词指定 > 节日池 > 默认哥特裙（锚定句式缺一项形象就可能漂移，所以
        // 换装时哥特裙整体让位而不是叠加）
        String lower = scene.toLowerCase();
        String outfit = mentionsOutfit(lower) ? ""
                : withTrailingComma(java.util.Optional.ofNullable(holidayOutfit(LocalDate.now()))
                        .orElse(OUTFIT));
        // 表情优先级：场景词自带 > 情绪标签 > 表情池随机（"都是一个表情"的根因是从没带过表情）
        String expression;
        if (EXPRESSION_KEYWORDS.stream().anyMatch(lower::contains)) {
            expression = "";
        } else if (emotion != null && EMOTION_EXPRESSIONS.containsKey(emotion)) {
            expression = EMOTION_EXPRESSIONS.get(emotion) + ", ";
        } else {
            expression = DEFAULT_EXPRESSIONS.get(java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(DEFAULT_EXPRESSIONS.size())) + ", ";
        }
        return identity + ", " + outfit + "upper body, " + scene + ", " + expression + QUALITY;
    }

    /** 服饰词后面补 ", "（换装时空服饰词则什么都不加） */
    private static String withTrailingComma(String s) {
        return s.isEmpty() ? "" : s + ", ";
    }

    /**
     * 表情包：上半身大特写（帽子猫耳必须保留）+ 模型给的表情/动作 + 随机简单背景 + 质量词。
     *
     * @param expressionTags 模型给的表情描述，可为空
     */
    public static String composeMeme(String expressionTags) {
        String expr = sanitize(expressionTags);
        // 模型没指定背景时从背景池随机抽（2026-11-03 扩容：不再永远一个底色）
        String background = mentionsBackground(expr) ? expr + ", " + QUALITY
                : expr + ", " + MEME_BACKGROUNDS.get(java.util.concurrent.ThreadLocalRandom.current()
                        .nextInt(MEME_BACKGROUNDS.size())) + ", " + QUALITY;
        return IDENTITY + ", hat, upper body, close-up, " + background;
    }

    /**
     * 清洗模型输出的标签片段：
     * ① 只取第一行（防换行注入）② 剥离 [] {} 引号竖线 等结构字符
     * ③ 连续逗号/空格折叠 ④ 截断到 200 字符。空输入回落 "smile"。
     */
    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "smile";
        }
        String firstLine = raw.split("\\r?\\n", 2)[0];
        String cleaned = firstLine
                .replaceAll("[\\[\\]{}()\"'|`]", " ")
                .replaceAll("\\s*,\\s*,+", ", ")   // 连续逗号折叠
                .replaceAll("\\s{2,}", " ")
                .trim();
        // 去掉首尾悬挂逗号
        while (cleaned.startsWith(",")) cleaned = cleaned.substring(1).trim();
        while (cleaned.endsWith(",")) cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        if (cleaned.isEmpty()) {
            return "smile";
        }
        return cleaned.length() > MAX_TAGS_LEN ? cleaned.substring(0, MAX_TAGS_LEN).trim() : cleaned;
    }
}
