package com.zh.image;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 立绘提示词模板。
 *
 * <p>把身份特征与服装描述固化为常量，是为了保证不同场景生成的图
 * 始终是同一个人物形象，不会每张脸都不一样。
 */
public final class ImagePrompts {

    private ImagePrompts() {
    }

    static final String IDENTITY =
            "youyou, chibi, 1girl, solo, white hair, very long hair, purple eyes, "
                    + "small black hat between translucent jelly cat ears, pink flowers inside ears";

    static final String OUTFIT =
            "black dress, purple dress, pink bow, belt, lace";

    static final String QUALITY = "best quality, masterpiece";

    public static final String NEGATIVE =
            "lowres, bad anatomy, bad hands, extra digits, worst quality, low quality, "
                    + "jpeg artifacts, signature, watermark, blurry, text, error";

    static final String IDENTITY_3D =
            "youyou, 1girl, solo, white hair, very long hair, purple eyes, "
                    + "small black hat held between two large translucent purple jelly cat ear clips, "
                    + "pink flowers inside ears, black bow on hat";

    public static final String NEGATIVE_3D =
            NEGATIVE + ", elf ears, pointy ears, long ears, chibi";

    private static final int MAX_TAGS_LEN = 200;

    static final Map<String, String> EMOTION_EXPRESSIONS = Map.of(
            "happy", "smile, open mouth, :d",
            "veryhappy", "laughing, :d, arms up, cheering",
            "angry", "angry, puffed cheeks",
            "sad", "crying, tears, teary-eyed",
            "shy", "blush, shy, looking away",
            "confused", "confused, tilted head"
    );

    private static final List<String> OUTFIT_KEYWORDS = List.of(
            "uniform", "hoodie", "kimono", "yukata", "hanfu", "coat", "jacket",
            "sweater", "sailor", "serafuku", "costume", "swimsuit", "shirt",
            "apron", "pajamas", "witch", "santa", "christmas", "dress", "skirt",
            "clothes", "outfit", "overalls", "gown"
    );

    static String holidayOutfit(LocalDate date) {
        int m = date.getMonthValue();
        int d = date.getDayOfMonth();
        if (m == 10 && d >= 24 && d <= 31) {
            return "witch, halloween costume";
        }
        if (m == 12 && d >= 15 && d <= 28) {
            return "santa costume, christmas";
        }
        if ((m == 12 && d >= 29) || (m == 1 && d <= 3)) {
            return "kimono, japanese clothes";
        }
        return null;
    }

    static final List<String> MEME_BACKGROUNDS = List.of(
            "simple background",
            "simple white background",
            "simple pink background",
            "simple purple background",
            "simple grey background",
            "pastel background"
    );

    private static boolean mentionsBackground(String tags) {
        return tags.contains("background") || tags.contains("indoors")
                || tags.contains("outdoors") || tags.contains("scenery");
    }

    private static boolean mentionsOutfit(String lower) {
        return OUTFIT_KEYWORDS.stream().anyMatch(lower::contains);
    }

    static final List<String> DEFAULT_EXPRESSIONS = List.of(
            "smile, open mouth, :d",
            "laughing, :d, arms up, cheering",
            "blush, shy, looking away",
            "angry, puffed cheeks",
            "holding cake, eating, food",
            "smug, smirk"
    );

    private static final List<String> EXPRESSION_KEYWORDS = List.of(
            "smile", "laugh", "angry", "blush", "cry", "smug", "wink", "puffed",
            ":d", ":3", "eating", "shy", "happy", "grin", "smirk"
    );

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

    public static String composeSelfie(String sceneTags) {
        return composeSelfie(sceneTags, null);
    }

    public static String composeSelfie(String sceneTags, String emotion) {
        return composeSelfieWith(IDENTITY, sceneTags, emotion);
    }

    public static String composeSelfie3D(String sceneTags, String emotion) {
        return composeSelfieWith(IDENTITY_3D, sceneTags, emotion);
    }

    public static String negativeFor(String templateName) {
        return templateName != null && templateName.contains("_3d") ? NEGATIVE_3D : NEGATIVE;
    }

    private static String composeSelfieWith(String identity, String sceneTags, String emotion) {

        String scene = sanitize(sceneTags);
        if ("smile".equals(scene)) {

            scene = DEFAULT_SCENES.get(java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(DEFAULT_SCENES.size()));
        }

        String lower = scene.toLowerCase();
        String outfit = mentionsOutfit(lower) ? ""
                : withTrailingComma(java.util.Optional.ofNullable(holidayOutfit(LocalDate.now()))
                        .orElse(OUTFIT));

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

    private static String withTrailingComma(String s) {
        return s.isEmpty() ? "" : s + ", ";
    }

    public static String composeMeme(String expressionTags) {
        String expr = sanitize(expressionTags);

        String background = mentionsBackground(expr) ? expr + ", " + QUALITY
                : expr + ", " + MEME_BACKGROUNDS.get(java.util.concurrent.ThreadLocalRandom.current()
                        .nextInt(MEME_BACKGROUNDS.size())) + ", " + QUALITY;
        return IDENTITY + ", hat, upper body, close-up, " + background;
    }

    public static String sanitize(String raw) {
        if (raw == null || raw.isBlank()) {
            return "smile";
        }
        String firstLine = raw.split("\\r?\\n", 2)[0];
        String cleaned = firstLine
                .replaceAll("[\\[\\]{}()\"'|`]", " ")
                .replaceAll("\\s*,\\s*,+", ", ")
                .replaceAll("\\s{2,}", " ")
                .trim();

        while (cleaned.startsWith(",")) cleaned = cleaned.substring(1).trim();
        while (cleaned.endsWith(",")) cleaned = cleaned.substring(0, cleaned.length() - 1).trim();
        if (cleaned.isEmpty()) {
            return "smile";
        }
        return cleaned.length() > MAX_TAGS_LEN ? cleaned.substring(0, MAX_TAGS_LEN).trim() : cleaned;
    }
}
