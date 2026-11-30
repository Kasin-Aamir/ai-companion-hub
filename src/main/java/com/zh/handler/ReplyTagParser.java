package com.zh.handler;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 回复标签统一解析器（P0 基础设施，PLAN §6.2）
 * <p>
 * 收敛原先散落在 MessageHandler 里的三处内联解析：
 * ① SEARCH_IMG_PATTERN 搜图正则；② [img:selfie] 包含判断；③ extractEmotion 硬编码情绪列表 + "[...]" 粗暴清洗。
 * <p>
 * 规则：
 * <ul>
 *   <li>图标签（搜图 / 自拍）与情绪标签互斥，只取第一个命中；</li>
     *   <li>优先级：search_img &gt; img:selfie &gt; meme &gt; 情绪（PLAN §14：meme 也是图）；</li>
 *   <li>cleanText 在解析器内一次扫描完成（不再多次正则）；</li>
 *   <li>{@code [voice]} 是<b>独立维度、逐段生效</b>：不参与图片互斥，可与情绪标签同时出现；
 *       一条回复里可以出现多个，模型想让哪一段用语音说就在那一段加一个
 *       （2026-11-02 起由模型显式决定发几条语音，不再看随机数）。</li>
 *   <li><b>分段</b>（2026-11-02 调整）：分段边界 = 显式 {@code |} + 换行。句末标点（{@code 。！？!?}）
 *       <b>不再自动切分</b>——否则模型写几个短句就散成一串小气泡（"哈？""哼！""怕了吧！"各占一条）。
 *       模型想手动分条时用 {@code |} 或换行表达。</li>
 * </ul>
 */
public class ReplyTagParser {

    /** 匹配 [search_img: 关键词]（兼容全角冒号），与原 MessageHandler 内联正则语义一致 */
    private static final Pattern SEARCH_IMG_PATTERN = Pattern.compile("\\[search_img[:：]\\s*(.*?)\\]");

    /** 情绪标签白名单（情绪同时决定语音语调） */
    private static final List<String> EMOTIONS = List.of("happy", "angry", "confused", "daily", "sad", "shy", "veryhappy");

    /**
     * 自拍标签（PLAN §14 升级）：[img:selfie] 裸标签 或 [img:selfie:场景描述] 带参形态。
     * 场景描述是 danbooru 风格英文短语（如 cafe, holding cup），生图时拼进提示词；
     * 裸标签时场景回落默认值。冒号可选、大小写不敏感。
     */
    private static final Pattern SELFIE_PATTERN = Pattern.compile("\\[img:selfie[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    /**
     * 表情包标签（PLAN §14 新增）：[meme] 裸标签 或 [meme:表情描述]（如 smug, half-closed eyes）。
     * 与情绪标签互斥优先（表情包也是图），群聊可用（表情包是群聊利器，自拍仍限私聊）。
     */
    private static final Pattern MEME_PATTERN = Pattern.compile("\\[meme[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    /** 语音标签：模型显式要求"这句用语音说"（2026-11-02 新增，替代原来恒真的随机判断） */
    private static final String VOICE_TAG = "[voice]";

    /** 说说标签（PLAN §12）：[zone] 同步发本轮回复；[zone:正文] 发标签里指定的内容（可与私聊说的不一样）。冒号可选、大小写不敏感 */
    private static final Pattern ZONE_PATTERN = Pattern.compile("\\[zone[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    /** 朋友圈标签（PLAN §13，与 zone 同构）：[moment] / [moment:正文]，发到微信朋友圈 */
    private static final Pattern MOMENT_PATTERN = Pattern.compile("\\[moment[:：]?\\s*(.*?)\\]", Pattern.CASE_INSENSITIVE);

    /**
     * 解析回复，产出标签分发结果。
     * 一次线性扫描完成 cleanText 清洗与标签收集，之后按固定优先级裁决唯一命中项。
     * <p>
     * 2026-11-02：按 {@code |} / 换行切好分段，并记录<b>每一段自己是否带 [voice]</b>，
     * 因此一轮回复里可以有多条语音（模型加几个 [voice] 就发几条）。句末标点不再自动分段，
     * 避免回复被拆成大量碎片气泡。
     */
    public ReplyTags parse(String reply) {
        if (reply == null || reply.isEmpty()) {
            return new ReplyTags(null, false, null, false, null, null, false, null, false, null, "", List.of());
        }

        String searchKeyword = null;
        boolean selfie = false;
        String selfieScene = null;
        boolean meme = false;
        String memeContent = null;
        String emotion = null;
        boolean zone = false;
        String zoneContent = null;
        boolean moment = false;
        String momentContent = null;

        // 分段文本 + 每段的语音标记（| / 换行切，与 cleanText 一一对应）
        List<StringBuilder> partTexts = new ArrayList<>();
        List<Boolean> partVoice = new ArrayList<>();
        partTexts.add(new StringBuilder());
        partVoice.add(false);

        StringBuilder sb = new StringBuilder(reply.length());
        int i = 0;
        while (i < reply.length()) {
            char c = reply.charAt(i);

            // 换行是硬边界：模型用两行写两句话时才分条，普通句末标点不分
            if (c == '\n' || c == '\r') {
                sb.append(c);
                startNewPart(partTexts, partVoice);
                i++;
                continue;
            }

            if (c == '[') {
                int close = reply.indexOf(']', i);
                if (close > i) {
                    String tag = reply.substring(i, close + 1);
                    if (searchKeyword == null) {
                        Matcher m = SEARCH_IMG_PATTERN.matcher(tag);
                        if (m.matches()) searchKeyword = m.group(1).trim();
                    }
                    if (!selfie) {
                        Matcher sm = SELFIE_PATTERN.matcher(tag);
                        if (sm.matches()) {
                            selfie = true;
                            String sc = sm.group(1).trim();
                            if (!sc.isEmpty()) selfieScene = sc; // 裸 [img:selfie] 时为 null（场景回落默认值）
                        }
                    }
                    if (!meme) {
                        Matcher mm = MEME_PATTERN.matcher(tag);
                        if (mm.matches()) {
                            meme = true;
                            String mc = mm.group(1).trim();
                            if (!mc.isEmpty()) memeContent = mc; // 裸 [meme] 时为 null（表情回落默认值）
                        }
                    }
                    if (!zone) {
                        Matcher zm = ZONE_PATTERN.matcher(tag);
                        if (zm.matches()) {
                            zone = true;
                            String zc = zm.group(1).trim();
                            if (!zc.isEmpty()) zoneContent = zc; // 空 = 同步发本轮回复正文
                        }
                    }
                    if (!moment) {
                        Matcher mm = MOMENT_PATTERN.matcher(tag);
                        if (mm.matches()) {
                            moment = true;
                            String mc = mm.group(1).trim();
                            if (!mc.isEmpty()) momentContent = mc; // 空 = 同步发本轮回复正文
                        }
                    }
                    if (VOICE_TAG.equalsIgnoreCase(tag)) {
                        // 标记落在"当前这一段"上：段首的 [voice] 或段尾的 [voice] 效果一致
                        partVoice.set(partVoice.size() - 1, true);
                    }
                    if (emotion == null) {
                        String inner = tag.substring(1, tag.length() - 1);
                        if (EMOTIONS.contains(inner)) emotion = inner;
                    }
                    i = close + 1;
                    continue;
                }
            }
            if (c == '|') {
                // 竖线只进 cleanText（保持旧行为），分段缓冲里不保留
                sb.append(c);
                startNewPart(partTexts, partVoice);
                i++;
                continue;
            }
            sb.append(c);
            partTexts.get(partTexts.size() - 1).append(c);
            i++;
        }

        List<ReplySegment> segments = new ArrayList<>(partTexts.size());
        for (int k = 0; k < partTexts.size(); k++) {
            String text = partTexts.get(k).toString().trim();
            if (!text.isEmpty()) {
                segments.add(new ReplySegment(text, partVoice.get(k)));
            }
        }
        boolean anyVoice = segments.stream().anyMatch(ReplySegment::voice);

        String cleanText = sb.toString().trim();
        // 互斥裁决：search > selfie > meme > emotion（meme 也是图，PLAN §14）
        // 注意：voice 不参与图片互斥 —— 语音是"说话方式"，可以和情绪标签同时存在
        // zone 同理是"是否同步发空间"的独立维度，与上面四者可叠加
        if (searchKeyword != null) {
            return new ReplyTags(searchKeyword, false, null, false, null, null, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        if (selfie) {
            // 2026-11-03 情绪联动：emotion 不再被图标签互斥丢弃——生图要用它决定照片表情
            return new ReplyTags(null, true, selfieScene, false, null, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        if (meme) {
            return new ReplyTags(null, false, null, true, memeContent, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
        }
        return new ReplyTags(null, false, null, false, null, emotion, zone, zoneContent, moment, momentContent, cleanText, segments);
    }

    /** 开一个全新的发送段（空段会在最后统一丢弃，连续换行/标点不会发出空消息） */
    private static void startNewPart(List<StringBuilder> partTexts, List<Boolean> partVoice) {
        partTexts.add(new StringBuilder());
        partVoice.add(false);
    }

    /**
     * 一个准备发送的分段。
     *
     * @param text  已剥离标签、已 trim 的文本
     * @param voice 该段是否要求用语音发送（带 [voice]）
     */
    public record ReplySegment(String text, boolean voice) {
    }

    /**
     * 解析结果值对象。
     *
     * @param searchKeyword 搜图关键词，[search_img:xx] 命中时非空
     * @param selfie        是否带 [img:selfie] 自拍标签（PLAN §14 支持带参 [img:selfie:场景]）
     * @param selfieScene   [img:selfie:场景] 指定的场景描述；裸 [img:selfie] 时为 null（回落默认）
     * @param meme          是否带 [meme] 表情包标签（PLAN §14 新增）
     * @param memeContent   [meme:表情] 指定的表情描述；裸 [meme] 时为 null
     * @param emotion       情绪标签（happy/angry/confused/daily/sad/shy/veryhappy，同时决定语音语调）
     * @param zone          是否带 [zone] 标签（PLAN §12：把内容发到QQ空间说说；与情绪/搜图/语音可叠加）
     * @param zoneContent   [zone:正文] 指定的空间文案；裸 [zone] 时为 null（= 同步发本轮回复正文）
     * @param moment        是否带 [moment] 标签（PLAN §13：发到微信朋友圈，与 zone 同构）
     * @param momentContent [moment:正文] 指定的朋友圈文案；裸 [moment] 时为 null
     * @param cleanText     剥离全部 [...] 标签后的整段纯文本（仍保留 |，供日志/兼容使用）
     * @param segments      按 | 切好、已去空段的发送分段，每段自带语音标记
     */
    public record ReplyTags(String searchKeyword, boolean selfie, String selfieScene,
                            boolean meme, String memeContent, String emotion, boolean zone,
                            String zoneContent, boolean moment, String momentContent,
                            String cleanText, List<ReplySegment> segments) {

        /**
         * 是否命中任意一类图/标签（用于判断"要不要发图"）。
         * <p>
         * 2026-11-02 起语音改由 {@link #segments()} 里每段的 voice 决定，不再受本方法影响。
         * PLAN §14：meme 表情包也算图标签。
         */
        public boolean hasAnyImageTag() {
            return searchKeyword != null || selfie || meme || emotion != null;
        }

        /** 本轮是否至少有一段语音 */
        public boolean hasVoice() {
            return segments.stream().anyMatch(ReplySegment::voice);
        }

        /**
         * 展示用全文：按分段用换行拼接（PLAN §11）。
         * cleanText 刻意保留 {@code |}（旧行为，供日志/兼容），但 UI 展示不该出现竖线 ——
         * 桌宠气泡与通话记录统一走本方法。
         */
        public String displayText() {
            if (segments == null || segments.isEmpty()) return cleanText;
            StringBuilder sb = new StringBuilder();
            for (ReplySegment s : segments) {
                if (s.text() == null || s.text().isBlank()) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(s.text().trim());
            }
            return sb.length() > 0 ? sb.toString() : cleanText;
        }

        /** 本轮语音条数（模型加了几个 [voice] 就是几个，空段不计） */
        public long voiceCount() {
            return segments.stream().filter(ReplySegment::voice).count();
        }
    }
}
