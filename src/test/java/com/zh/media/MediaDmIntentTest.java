package com.zh.media;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * MediaDmIntent 的单元测试。
 *
 * 覆盖正常路径与主要边界，确保行为改动时有回归保护。
 */
class MediaDmIntentTest {

    @Test
    void 评论意图命中() {
        assertTrue(MediaDmService.looksLikeCommentRequest("去评论一下"));
        assertTrue(MediaDmService.looksLikeCommentRequest("给这个视频评论一下"));
        assertTrue(MediaDmService.looksLikeCommentRequest("写个评论"));
        assertTrue(MediaDmService.looksLikeCommentRequest("去评论区冒个泡"));
        assertTrue(MediaDmService.looksLikeCommentRequest("帮我评论那条视频"));
    }

    @Test
    void 评论意图不命中普通闲聊() {
        assertFalse(MediaDmService.looksLikeCommentRequest("笨蛋人呢"));
        assertFalse(MediaDmService.looksLikeCommentRequest("评论区好吵啊（只是闲聊，不是指令）"));
        assertFalse(MediaDmService.looksLikeCommentRequest(null));
    }

    @Test
    void 命中常见分享说法() {
        assertTrue(MediaDmService.looksLikeShareRequest("给我分享视频"));
        assertTrue(MediaDmService.looksLikeShareRequest("分享一个你刚看的视频"));
        assertTrue(MediaDmService.looksLikeShareRequest("发个视频"));
        assertTrue(MediaDmService.looksLikeShareRequest("来点视频"));
        assertTrue(MediaDmService.looksLikeShareRequest("给我发个视频"));
        assertTrue(MediaDmService.looksLikeShareRequest("视频发给我"));
        assertTrue(MediaDmService.looksLikeShareRequest("来个卡片"));
    }

    @Test
    void 普通闲聊不命中() {
        assertFalse(MediaDmService.looksLikeShareRequest("笨蛋人呢"));
        assertFalse(MediaDmService.looksLikeShareRequest("你睡了吗"));
        assertFalse(MediaDmService.looksLikeShareRequest("哈？"));
        assertFalse(MediaDmService.looksLikeShareRequest(""));
        assertFalse(MediaDmService.looksLikeShareRequest(null));
    }
}
