package com.zh.handler;

import com.zh.handler.ReplyTagParser.ReplyTags;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ReplyTagParser 单元测试（PLAN §6.8）：纯逻辑，不依赖 Spring/Redis/MySQL
 * 覆盖：纯文本 / 搜图 / 自拍 / 情绪 / 双标签（只取第一个）/ 带 | 分段
 */
class ReplyTagParserTest {

    private ReplyTagParser parser;

    @BeforeEach
    void setUp() {
        parser = new ReplyTagParser();
    }



    @Test
    @DisplayName("分段：换行切分；句末标点不再自动切，避免碎片气泡")
    void sentenceSplitting() {
        // 截图里的情况：两句用换行分隔，必须发成两条独立消息
        ReplyTags lines = parser.parse("分明是你那破音箱不行，关幽幽什么事\n行吧行吧，新嗓子再伺候一次");
        assertEquals(2, lines.segments().size());
        assertEquals("分明是你那破音箱不行，关幽幽什么事", lines.segments().get(0).text());
        assertEquals("行吧行吧，新嗓子再伺候一次", lines.segments().get(1).text());

        // 短回复里的句末标点不切分（2026-11-02 起不再按标点切；2026-12-07 只对 ≥45 字长回复兜底切）
        ReplyTags punctuated = parser.parse("第一句。第二句！第三句？");
        assertEquals(1, punctuated.segments().size());
        assertEquals("第一句。第二句！第三句？", punctuated.segments().get(0).text());

        // 连续标点自然也是一整条
        ReplyTags combined = parser.parse("真的吗？！我才不信。");
        assertEquals(1, combined.segments().size());
        assertEquals("真的吗？！我才不信。", combined.segments().get(0).text());

        // 语音标记逐段生效
        ReplyTags voiceFirst = parser.parse("[voice] 第一段|第二段");
        assertEquals(2, voiceFirst.segments().size());
        assertTrue(voiceFirst.segments().get(0).voice());
        assertFalse(voiceFirst.segments().get(1).voice());

        ReplyTags voicePerLine = parser.parse("[voice] 第一行\n[voice] 第二行");
        assertEquals(2, voicePerLine.segments().size());
        assertTrue(voicePerLine.segments().stream().allMatch(ReplyTagParser.ReplySegment::voice));
    }

    @Test
    @DisplayName("带 | 分段：竖线保留在 cleanText，由上层拆分；未闭合方括号保留原文")
    void segments_andUnclosed() {
        ReplyTags tags = parser.parse("第一段|第二段[daily]|第三段");
        assertEquals("第一段|第二段|第三段", tags.cleanText());
        assertEquals("daily", tags.emotion());

        // 未闭合 [ 不会吞掉后面所有文本
        ReplyTags unclosed = parser.parse("这里有[未闭合的方括号");
        assertEquals("这里有[未闭合的方括号", unclosed.cleanText());
    }

    @Test
    @DisplayName("语音标签逐段生效：哪段带 [voice] 哪段就发语音，想发几条就加几个")
    void voiceTagPerSegment() {
        ReplyTags one = parser.parse("哼，笨蛋 [voice]");
        assertEquals(1, one.voiceCount());
        assertFalse(one.hasAnyImageTag());
        assertEquals("哼，笨蛋", one.segments().get(0).text());
        assertTrue(one.segments().get(0).voice());

        // 只有中间那段要语音，前后照常打字
        ReplyTags mixed = parser.parse("我先打字 | 这句用嗓子说 [voice] | 又打字");
        assertEquals(3, mixed.segments().size());
        assertFalse(mixed.segments().get(0).voice());
        assertTrue(mixed.segments().get(1).voice());
        assertFalse(mixed.segments().get(2).voice());
        assertEquals("这句用嗓子说", mixed.segments().get(1).text());

        // 模型想发几条就发几条：两段各加一个
        ReplyTags two = parser.parse("第一句 [voice] | 第二句 [voice]");
        assertEquals(2, two.voiceCount());
        assertTrue(two.segments().stream().allMatch(ReplyTagParser.ReplySegment::voice));
        assertEquals("第一句", two.segments().get(0).text());
        assertEquals("第二句", two.segments().get(1).text());

        // 与情绪/搜图共存（老逻辑里带 [shy] 被判成"有图标签"→ 永远发不出语音）
        ReplyTags withEmotion = parser.parse("讨厌啦 [shy] [voice]");
        assertTrue(withEmotion.hasVoice());
        assertEquals("shy", withEmotion.emotion());
        assertTrue(parser.parse("摸摸头 [shy] [voice]").hasVoice());
        assertTrue(parser.parse("看这个 [search_img:猫] [voice]").hasVoice());

        // 大小写不敏感；单段回复也能发语音（不再要求 segments.size() > 1）
        assertTrue(parser.parse("嗯 [VOICE]").hasVoice());
        assertFalse(parser.parse("普通一句").hasVoice());
    }

    @Test
    @DisplayName("空的语音段不占一条语音（[voice] 落在空段里随空段一起丢弃）")
    void voiceOnEmptySegmentDropped() {
        ReplyTags tags = parser.parse("正文 [voice] | [voice] | 尾巴");
        assertEquals(2, tags.segments().size());
        assertEquals(1, tags.voiceCount());
        assertEquals("正文", tags.segments().get(0).text());
        assertEquals("尾巴", tags.segments().get(1).text());
    }

    @Test
    @DisplayName("历史标记 [语音] 不会被当成发语音的指令，且一定从正文剥离")
    void voiceHistoryMarkNotATrigger() {
        // 模型从历史里学到 [语音] 后可能模仿输出，这里必须既不触发语音、也不泄漏到聊天内容
        ReplyTags tags = parser.parse("[语音] 早上好呀");
        assertFalse(tags.hasVoice());
        assertEquals(0, tags.voiceCount());
        assertEquals("早上好呀", tags.cleanText());
    }

    @Test
    @DisplayName("displayText 按段换行拼接，不出现竖线（桌宠气泡/通话记录用，PLAN §11）")
    void displayTextJoinsSegmentsWithoutPipe() {
        ReplyTags tags = parser.parse("第一句 [voice] | 第二句 | 第三句 [shy]");
        assertEquals("第一句\n第二句\n第三句", tags.displayText());
        // cleanText 保持旧行为（保留竖线，供日志/兼容）
        assertTrue(tags.cleanText().contains("|"));

        // 无分段/单段：原样返回（标签仍剥）
        assertEquals("只有一句", parser.parse("只有一句").displayText());
        assertEquals("带情绪", parser.parse("带情绪 [shy]").displayText());
    }

    @Test
    @DisplayName("[zone] 标签（PLAN §12）：剥离干净、独立维度可叠加，不参与图片互斥")
    void zoneTag() {
        // 基本：zone 命中，正文剥掉标签
        ReplyTags basic = parser.parse("今天也是想主人的一天 [zone]");
        assertTrue(basic.zone());
        assertEquals("今天也是想主人的一天", basic.cleanText());
        assertEquals("今天也是想主人的一天", basic.displayText());

        // 大小写不敏感；无标签时为 false
        assertTrue(parser.parse("哼 [ZONE]").zone());
        assertFalse(parser.parse("普通一句").zone());

        // 独立维度：与情绪标签共存，情绪解析不受影响
        ReplyTags withEmotion = parser.parse("开心！ [happy] [zone]");
        assertTrue(withEmotion.zone());
        assertEquals("happy", withEmotion.emotion());

        // 与搜图共存：搜图优先级不变，zone 也保留
        ReplyTags withSearch = parser.parse("看这个 [search_img:猫] [zone]");
        assertTrue(withSearch.zone());
        assertEquals("猫", withSearch.searchKeyword());

        // 与分段/语音共存：displayText 拼出的是要发到空间的内容
        ReplyTags multi = parser.parse("第一段 [voice] | 第二段 [zone]");
        assertTrue(multi.zone());
        assertEquals("第一段\n第二段", multi.displayText());
    }

    @Test
    @DisplayName("[zone:正文] 带参形态（PLAN §12）：空间文案可与私聊回复不同，参数剥离干净")
    void zoneTagWithContent() {
        // 带参：zone 命中，正文独立
        ReplyTags withContent = parser.parse("哼，就知道你离不开我 [zone:今天也是被主人使唤的一天，但还挺开心]");
        assertTrue(withContent.zone());
        assertEquals("今天也是被主人使唤的一天，但还挺开心", withContent.zoneContent());
        assertEquals("哼，就知道你离不开我", withContent.cleanText());
        assertEquals("哼，就知道你离不开我", withContent.displayText());

        // 全角冒号兼容（与 search_img 一致）
        assertTrue(parser.parse("好耶 [zone：全角冒号也认]").zone());
        assertEquals("全角冒号也认", parser.parse("好耶 [zone：全角冒号也认]").zoneContent());

        // 裸 [zone]：zoneContent 为 null（= 同步发本轮回复正文）
        assertNull(parser.parse("同步这句 [zone]").zoneContent());
        assertTrue(parser.parse("同步这句 [zone]").zone());

        // 私聊内容里的 [zone:] 参数文本必须从聊天正文剥掉，不会念出来
        assertFalse(parser.parse("chat [zone:secret]").cleanText().contains("secret"));

        // 大小写不敏感
        assertTrue(parser.parse("嗯 [ZONE:深夜破防]").zone());
        assertEquals("深夜破防", parser.parse("嗯 [ZONE:深夜破防]").zoneContent());
    }

    @Test
    @DisplayName("[meme] 表情包标签（PLAN §14）：裸标签/带参、参与图片互斥、参数从正文剥离")
    void memeTag() {
        // 带参：表情描述独立携带
        ReplyTags withContent = parser.parse("切，就这？ [meme:smug, half-closed eyes]");
        assertTrue(withContent.meme());
        assertEquals("smug, half-closed eyes", withContent.memeContent());
        assertEquals("切，就这？", withContent.cleanText());
        assertTrue(withContent.hasAnyImageTag(), "meme 也算图标签");

        // 裸标签：memeContent 为 null（表情回落默认值）
        ReplyTags bare = parser.parse("看表情 [meme]");
        assertTrue(bare.meme());
        assertNull(bare.memeContent());

        // 大小写 + 全角冒号
        assertTrue(parser.parse("哼 [MEME：得意]").meme());
        assertEquals("得意", parser.parse("哼 [MEME：得意]").memeContent());

        // 图片互斥：meme 优先于情绪标签（只发 meme 不发情绪消息），但 emotion 保留下来
        // 供生图联动决定照片表情（2026-11-03），voice 仍逐段生效
        ReplyTags vsEmotion = parser.parse("得意 [meme:smug] [shy] [voice]");
        assertTrue(vsEmotion.meme());
        assertEquals("shy", vsEmotion.emotion(), "emotion 保留给生图情绪联动");
        assertTrue(vsEmotion.hasVoice());

        // selfie 优先于 meme（都出现时只发自拍）
        ReplyTags vsSelfie = parser.parse("[img:selfie] [meme:smug]");
        assertTrue(vsSelfie.selfie());
        assertFalse(vsSelfie.meme());

        // 与 zone 可叠加
        ReplyTags withZone = parser.parse("发出去 [meme:laughing] [zone:今日份表情包]");
        assertTrue(withZone.meme());
        assertTrue(withZone.zone());
        assertFalse(withZone.cleanText().contains("laughing"), "标签参数必须从聊天正文剥离");
    }

    @Test
    @DisplayName("[img:selfie:场景] 带参形态（PLAN §14）：场景描述独立携带，裸标签时为 null")
    void selfieTagWithScene() {
        // 带参
        ReplyTags withScene = parser.parse("看我的新照片！ [img:selfie:cafe, holding cup, sitting]");
        assertTrue(withScene.selfie());
        assertEquals("cafe, holding cup, sitting", withScene.selfieScene());
        assertFalse(withScene.cleanText().contains("cafe"), "场景参数必须从聊天正文剥离");

        // 裸标签：selfieScene 为 null（场景回落默认值），老用法不回归
        ReplyTags bare = parser.parse("给你看看我 [img:selfie]");
        assertTrue(bare.selfie());
        assertNull(bare.selfieScene());

        // 大小写不敏感（老测试语义保持）
        assertTrue(parser.parse("嗯 [IMG:SELFIE:park, waving]").selfie());
        assertEquals("park, waving", parser.parse("嗯 [IMG:SELFIE:park, waving]").selfieScene());
    }

    @Test
    @DisplayName("[moment] 标签（PLAN §13）：与 zone 同构，发微信朋友圈，两标签可共存")
    void momentTag() {
        // 带参
        ReplyTags withContent = parser.parse("哼 [moment:凌晨三点，城市睡着了]");
        assertTrue(withContent.moment());
        assertEquals("凌晨三点，城市睡着了", withContent.momentContent());
        assertFalse(withContent.zone(), "moment 与 zone 是两个独立渠道");

        // 裸标签
        ReplyTags bare = parser.parse("这句也发朋友圈 [moment]");
        assertTrue(bare.moment());
        assertNull(bare.momentContent());

        // 大小写 + 全角冒号
        assertTrue(parser.parse("嗯 [MOMENT：大小写全角都认]").moment());
        assertEquals("大小写全角都认", parser.parse("嗯 [MOMENT：大小写全角都认]").momentContent());

        // zone + moment 共存：一次回复同时投两个渠道
        ReplyTags both = parser.parse("开心！ [zone:空间版] [moment:朋友圈版]");
        assertTrue(both.zone());
        assertEquals("空间版", both.zoneContent());
        assertTrue(both.moment());
        assertEquals("朋友圈版", both.momentContent());
        assertFalse(both.cleanText().contains("空间版"), "标签参数必须从聊天正文剥离");
    }
}
