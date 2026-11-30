package com.zh.agent.component;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** ReminderParser 纯逻辑单测（铁律③）：时间解析全覆盖 */
class ReminderParserTest {

    /** 固定"现在"：2026-11-04（周三）10:15，保证可复现 */
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 4, 10, 15);

    private static ReminderParser.Parsed parse(String raw) {
        return ReminderParser.parse(raw, NOW);
    }

    @Test
    @DisplayName("明早八点叫我起床 → 明天08:00，正文留'起床'")
    void tomorrowMorning() {
        ReminderParser.Parsed p = parse("明早八点叫我起床");
        assertEquals(LocalDateTime.of(2026, 11, 5, 8, 0), p.remindAt());
        assertEquals("起床", p.content());
    }

    @Test
    @DisplayName("30分钟后开会 → 10:45，正文'开会'")
    void relativeMinutes() {
        ReminderParser.Parsed p = parse("提醒我30分钟后开会");
        assertEquals(NOW.plusMinutes(30), p.remindAt());
        assertEquals("开会", p.content());
    }

    @Test
    @DisplayName("半小时后提醒我吃饭 → 10:45")
    void halfHourLater() {
        ReminderParser.Parsed p = parse("半小时后提醒我吃饭");
        assertEquals(NOW.plusMinutes(30), p.remindAt());
        assertEquals("吃饭", p.content());
    }

    @Test
    @DisplayName("一个半小时后叫我 → 11:45（1.5小时）")
    void oneAndHalfHour() {
        ReminderParser.Parsed p = parse("一个半小时后叫我");
        assertEquals(NOW.plusMinutes(90), p.remindAt());
    }

    @Test
    @DisplayName("两小时后喝水 → 12:15（中文数字'两'=2）")
    void chineseNumeralHours() {
        ReminderParser.Parsed p = parse("两小时后提醒我喝水");
        assertEquals(NOW.plusHours(2), p.remindAt());
        assertEquals("喝水", p.content());
    }

    @Test
    @DisplayName("晚上8点半提醒我追剧 → 今天20:30（未过）")
    void tonightHalfPast() {
        ReminderParser.Parsed p = parse("晚上8点半提醒我追剧");
        assertEquals(LocalDateTime.of(2026, 11, 4, 20, 30), p.remindAt());
        assertEquals("追剧", p.content());
    }

    @Test
    @DisplayName("明天下午3点开会 → 明天15:00（下午+12）")
    void tomorrowAfternoon() {
        ReminderParser.Parsed p = parse("明天下午3点开会");
        assertEquals(LocalDateTime.of(2026, 11, 5, 15, 0), p.remindAt());
        assertEquals("开会", p.content());
    }

    @Test
    @DisplayName("8:30提醒我打卡 → 今天08:30 已过 → 顺延明天")
    void clockFormatRollover() {
        ReminderParser.Parsed p = parse("8:30提醒我打卡");
        assertEquals(LocalDateTime.of(2026, 11, 5, 8, 30), p.remindAt());
    }

    @Test
    @DisplayName("晚上11点提醒我睡觉 → 今天23:00（还没到）")
    void tonightEleven() {
        ReminderParser.Parsed p = parse("晚上11点提醒我睡觉");
        assertEquals(LocalDateTime.of(2026, 11, 4, 23, 0), p.remindAt());
    }

    @Test
    @DisplayName("提醒我8点起床（now=10:15 已过）→ 明天08:00")
    void bareTimeRollover() {
        ReminderParser.Parsed p = parse("提醒我8点起床");
        assertEquals(LocalDateTime.of(2026, 11, 5, 8, 0), p.remindAt());
    }

    @Test
    @DisplayName("十点半叫我 → 今天10:30（中文'十'=10）")
    void chineseTenThirty() {
        ReminderParser.Parsed p = parse("十点半叫我");
        assertEquals(LocalDateTime.of(2026, 11, 4, 10, 30), p.remindAt());
    }

    @Test
    @DisplayName("后天中午12点聚会 → 11-06 12:00")
    void dayAfterTomorrowNoon() {
        ReminderParser.Parsed p = parse("后天中午12点提醒我聚会");
        assertEquals(LocalDateTime.of(2026, 11, 6, 12, 0), p.remindAt());
        assertEquals("聚会", p.content());
    }

    @Test
    @DisplayName("叫你八点四十五分叫我 → 08:45（'X点M分'）")
    void hourMinuteForm() {
        ReminderParser.Parsed p = parse("八点四十五分叫我");
        assertEquals(LocalDateTime.of(2026, 11, 5, 8, 45), p.remindAt());
    }

    @Test
    @DisplayName("八点一刻叫我 → 08:15（'一刻'=15分钟，已过顺延明天）")
    void quarterForm() {
        ReminderParser.Parsed p = parse("八点一刻叫我");
        assertEquals(LocalDateTime.of(2026, 11, 5, 8, 15), p.remindAt());
    }

    @Test
    @DisplayName("没有时间表达 → null（'叫我小幽'不得误建提醒）")
    void noTimeReturnsNull() {
        assertNull(parse("叫我小幽就行"));
        assertNull(parse("提醒我要好好休息")); // 无时间词
        assertNull(parse("你今天真好看"));
        assertNull(parse(""));
        assertNull(parse(null));
    }

    @Test
    @DisplayName("正文剥不出内容时用兜底文案逻辑（content 空串由调用方替换）")
    void emptyContent() {
        ReminderParser.Parsed p = parse("十点整提醒我");
        assertEquals(LocalDateTime.of(2026, 11, 5, 10, 0), p.remindAt());
        assertEquals("", p.content());
    }

    @Test
    @DisplayName("非法时间拒绝：25点 / 8点99分 → null；99分钟后合法（60+分钟允许）")
    void invalidTimeRejected() {
        assertNull(parse("提醒我25点开会"));
        assertNull(parse("提醒我8点99分开会"));
        assertEquals(NOW.plusMinutes(99), parse("提醒我99分钟后开会").remindAt());
    }

    @Test
    @DisplayName("客气话剥除：'麻烦明早八点提醒我起床谢谢' → 正文'起床'")
    void politeFillerStripped() {
        ReminderParser.Parsed p = parse("麻烦明早八点提醒我起床谢谢");
        assertEquals("起床", p.content());
    }
}
