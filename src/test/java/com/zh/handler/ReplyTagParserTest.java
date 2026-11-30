package com.zh.handler;

import com.zh.handler.ReplyTagParser.ReplyTags;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ReplyTagParser 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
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

        ReplyTags lines = parser.parse("分明是你那破音箱不行，关幽幽什么事\n行吧行吧，新嗓子再伺候一次");
        assertEquals(2, lines.segments().size());
        assertEquals("分明是你那破音箱不行，关幽幽什么事", lines.segments().get(0).text());
        assertEquals("行吧行吧，新嗓子再伺候一次", lines.segments().get(1).text());

        ReplyTags punctuated = parser.parse("第一句。第二句！第三句？");
        assertEquals(1, punctuated.segments().size());
        assertEquals("第一句。第二句！第三句？", punctuated.segments().get(0).text());

        ReplyTags combined = parser.parse("真的吗？！我才不信。");
        assertEquals(1, combined.segments().size());
        assertEquals("真的吗？！我才不信。", combined.segments().get(0).text());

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

        ReplyTags mixed = parser.parse("我先打字 | 这句用嗓子说 [voice] | 又打字");
        assertEquals(3, mixed.segments().size());
        assertFalse(mixed.segments().get(0).voice());
        assertTrue(mixed.segments().get(1).voice());
        assertFalse(mixed.segments().get(2).voice());
        assertEquals("这句用嗓子说", mixed.segments().get(1).text());

        ReplyTags two = parser.parse("第一句 [voice] | 第二句 [voice]");
        assertEquals(2, two.voiceCount());
        assertTrue(two.segments().stream().allMatch(ReplyTagParser.ReplySegment::voice));
        assertEquals("第一句", two.segments().get(0).text());
        assertEquals("第二句", two.segments().get(1).text());

        ReplyTags withEmotion = parser.parse("讨厌啦 [shy] [voice]");
        assertTrue(withEmotion.hasVoice());
        assertEquals("shy", withEmotion.emotion());
        assertTrue(parser.parse("摸摸头 [shy] [voice]").hasVoice());
        assertTrue(parser.parse("看这个 [search_img:猫] [voice]").hasVoice());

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

        assertTrue(tags.cleanText().contains("|"));

        assertEquals("只有一句", parser.parse("只有一句").displayText());
        assertEquals("带情绪", parser.parse("带情绪 [shy]").displayText());
    }

    @Test
    @DisplayName("[zone] 标签（PLAN §12）：剥离干净、独立维度可叠加，不参与图片互斥")
    void zoneTag() {

        ReplyTags basic = parser.parse("今天也是想主人的一天 [zone]");
        assertTrue(basic.zone());
        assertEquals("今天也是想主人的一天", basic.cleanText());
        assertEquals("今天也是想主人的一天", basic.displayText());

        assertTrue(parser.parse("哼 [ZONE]").zone());
        assertFalse(parser.parse("普通一句").zone());

        ReplyTags withEmotion = parser.parse("开心！ [happy] [zone]");
        assertTrue(withEmotion.zone());
        assertEquals("happy", withEmotion.emotion());

        ReplyTags withSearch = parser.parse("看这个 [search_img:猫] [zone]");
        assertTrue(withSearch.zone());
        assertEquals("猫", withSearch.searchKeyword());

        ReplyTags multi = parser.parse("第一段 [voice] | 第二段 [zone]");
        assertTrue(multi.zone());
        assertEquals("第一段\n第二段", multi.displayText());
    }

    @Test
    @DisplayName("[zone:正文] 带参形态（PLAN §12）：空间文案可与私聊回复不同，参数剥离干净")
    void zoneTagWithContent() {

        ReplyTags withContent = parser.parse("哼，就知道你离不开我 [zone:今天也是被主人使唤的一天，但还挺开心]");
        assertTrue(withContent.zone());
        assertEquals("今天也是被主人使唤的一天，但还挺开心", withContent.zoneContent());
        assertEquals("哼，就知道你离不开我", withContent.cleanText());
        assertEquals("哼，就知道你离不开我", withContent.displayText());

        assertTrue(parser.parse("好耶 [zone：全角冒号也认]").zone());
        assertEquals("全角冒号也认", parser.parse("好耶 [zone：全角冒号也认]").zoneContent());

        assertNull(parser.parse("同步这句 [zone]").zoneContent());
        assertTrue(parser.parse("同步这句 [zone]").zone());

        assertFalse(parser.parse("chat [zone:secret]").cleanText().contains("secret"));

        assertTrue(parser.parse("嗯 [ZONE:深夜破防]").zone());
        assertEquals("深夜破防", parser.parse("嗯 [ZONE:深夜破防]").zoneContent());
    }

    @Test
    @DisplayName("[meme] 表情包标签（PLAN §14）：裸标签/带参、参与图片互斥、参数从正文剥离")
    void memeTag() {

        ReplyTags withContent = parser.parse("切，就这？ [meme:smug, half-closed eyes]");
        assertTrue(withContent.meme());
        assertEquals("smug, half-closed eyes", withContent.memeContent());
        assertEquals("切，就这？", withContent.cleanText());
        assertTrue(withContent.hasAnyImageTag(), "meme 也算图标签");

        ReplyTags bare = parser.parse("看表情 [meme]");
        assertTrue(bare.meme());
        assertNull(bare.memeContent());

        assertTrue(parser.parse("哼 [MEME：得意]").meme());
        assertEquals("得意", parser.parse("哼 [MEME：得意]").memeContent());

        ReplyTags vsEmotion = parser.parse("得意 [meme:smug] [shy] [voice]");
        assertTrue(vsEmotion.meme());
        assertEquals("shy", vsEmotion.emotion(), "emotion 保留给生图情绪联动");
        assertTrue(vsEmotion.hasVoice());

        ReplyTags vsSelfie = parser.parse("[img:selfie] [meme:smug]");
        assertTrue(vsSelfie.selfie());
        assertFalse(vsSelfie.meme());

        ReplyTags withZone = parser.parse("发出去 [meme:laughing] [zone:今日份表情包]");
        assertTrue(withZone.meme());
        assertTrue(withZone.zone());
        assertFalse(withZone.cleanText().contains("laughing"), "标签参数必须从聊天正文剥离");
    }

    @Test
    @DisplayName("[img:selfie:场景] 带参形态（PLAN §14）：场景描述独立携带，裸标签时为 null")
    void selfieTagWithScene() {

        ReplyTags withScene = parser.parse("看我的新照片！ [img:selfie:cafe, holding cup, sitting]");
        assertTrue(withScene.selfie());
        assertEquals("cafe, holding cup, sitting", withScene.selfieScene());
        assertFalse(withScene.cleanText().contains("cafe"), "场景参数必须从聊天正文剥离");

        ReplyTags bare = parser.parse("给你看看我 [img:selfie]");
        assertTrue(bare.selfie());
        assertNull(bare.selfieScene());

        assertTrue(parser.parse("嗯 [IMG:SELFIE:park, waving]").selfie());
        assertEquals("park, waving", parser.parse("嗯 [IMG:SELFIE:park, waving]").selfieScene());
    }

    @Test
    @DisplayName("[moment] 标签（PLAN §13）：与 zone 同构，发微信朋友圈，两标签可共存")
    void momentTag() {

        ReplyTags withContent = parser.parse("哼 [moment:凌晨三点，城市睡着了]");
        assertTrue(withContent.moment());
        assertEquals("凌晨三点，城市睡着了", withContent.momentContent());
        assertFalse(withContent.zone(), "moment 与 zone 是两个独立渠道");

        ReplyTags bare = parser.parse("这句也发朋友圈 [moment]");
        assertTrue(bare.moment());
        assertNull(bare.momentContent());

        assertTrue(parser.parse("嗯 [MOMENT：大小写全角都认]").moment());
        assertEquals("大小写全角都认", parser.parse("嗯 [MOMENT：大小写全角都认]").momentContent());

        ReplyTags both = parser.parse("开心！ [zone:空间版] [moment:朋友圈版]");
        assertTrue(both.zone());
        assertEquals("空间版", both.zoneContent());
        assertTrue(both.moment());
        assertEquals("朋友圈版", both.momentContent());
        assertFalse(both.cleanText().contains("空间版"), "标签参数必须从聊天正文剥离");
    }
}
