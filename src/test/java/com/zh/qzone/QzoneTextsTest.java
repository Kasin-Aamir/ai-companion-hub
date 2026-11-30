package com.zh.qzone;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * QzoneTexts 单元测试（PLAN §12，铁律⑤）：AI 输出 → 说说正文的纯函数清洗。
 * 三条触发路径（定时自决 / 主人指令 / [zone] 标签）共用，行为必须稳定。
 */
class QzoneTextsTest {

    @Test
    @DisplayName("正常正文：剥标签、竖线换逗号、原样保留")
    void normalizesContent() {
        assertEquals("今天也是想主人的一天",
                QzoneTexts.normalize("今天也是想主人的一天 [zone]"));
        assertEquals("早上好，中午吃火锅，晚上打游戏",
                QzoneTexts.normalize("早上好|中午吃火锅|晚上打游戏 [happy]"));
        assertEquals("带标签的", QzoneTexts.normalize("带标签的 [voice]"));
    }

    @Test
    @DisplayName("拒绝信号：NO 开头 / 拒绝词 / 空白 → null（她不想发）")
    void refusalsReturnNull() {
        assertNull(QzoneTexts.normalize("NO"));
        assertNull(QzoneTexts.normalize("no，今天没什么想发的"));
        assertNull(QzoneTexts.normalize("（系统：我不想发）今天不想发"));
        assertNull(QzoneTexts.normalize(null));
        assertNull(QzoneTexts.normalize("   "));
        assertNull(QzoneTexts.normalize("[zone]")); // 只剩标签 = 空正文
    }

    @Test
    @DisplayName("超长截断到 200 字，防止刷屏式长文")
    void truncatesLongContent() {
        StringBuilder longText = new StringBuilder();
        for (int i = 0; i < 50; i++) longText.append("今天天气不错哦，");
        String normalized = QzoneTexts.normalize(longText.toString());
        assertNotNull(normalized);
        assertEquals(200, normalized.length());
    }

    @Test
    @DisplayName("正文含 NO 字样但非开头（如英文单词）不误判拒绝")
    void noInsideContentIsNotRefusal() {
        String text = "学了个新单词 KNOWLEDGE，感觉自己棒棒的";
        assertEquals(text, QzoneTexts.normalize(text));
    }
}
