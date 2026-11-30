package com.zh.agent.component;

import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 日程提醒的时间解析（纯逻辑，无 Spring 依赖，单测覆盖——铁律③）。
 * 输入主人的自然语言指令（"明早八点叫我起床"），输出到点时间 + 提醒内容；
 * 解析不出时间返回 null（调用方据此回落：要么追问，要么当普通聊天交给 LLM）。
 *
 * 支持：
 *  相对时间：N分钟后 / 半小时后 / 一个半小时后 / N小时后 / N天后（含中文数字，两=2）
 *  绝对时间：[今天|明天|后天|明早|明晚|今晚] + [凌晨|早上|上午|中午|下午|晚上] H点[半|M分] / H[:：]MM
 *  无日期前缀且算出的时间已过 → 顺延到明天（晚上说"8点叫我起床"= 明早8点）
 */
public final class ReminderParser {

    private ReminderParser() {
    }

    /** 解析结果：remindAt 到点时间；content 提醒正文（去掉时间词和指令词后剩下的部分，可能为空串） */
    public record Parsed(LocalDateTime remindAt, String content) {
    }

    /** 中文数字（一~五十九，两=2）或阿拉伯数字 */
    private static final String CN_NUM = "(?:[零一二两三四五六七八九十]+|\\d{1,2})";

    /** 相对时间：30分钟后 / 半小时后 / 一个半小时后 / 两天之后 */
    private static final Pattern RELATIVE = Pattern.compile(
            "(一个半|" + CN_NUM + "|半)\\s*个?\\s*(分钟|小时|天)\\s*(之?后|以后)");

    /**
     * 绝对时间：[日期前缀] [时段前缀] 8[点/:/时][半|一刻|45分?][整]。
     * 日期前缀与时段前缀必须是两个独立可选组（"明天下午3点"两个都要吃掉）；
     * 小时后面必须跟 点/:/时，避免误匹配普通数字（如"166cm穿搭"）。
     */
    private static final Pattern ABSOLUTE = Pattern.compile(
            "(今天|明天|后天|今晚|明早|明晚)?\\s*(凌晨|早上|早晨|上午|中午|下午|晚上)?\\s*"
                    + "([零一二两三四五六七八九十]+|\\d{1,2})\\s*[:：点时]\\s*"
                    + "(半|[一二三]刻|([零一二两三四五六七八九十]+|\\d{1,2}))?\\s*分?整?");

    /** 正文开头要剥掉的指令词（剥完剩下的才是"提醒她到时候说什么"） */
    private static final Pattern LEADING_FILLER = Pattern.compile(
            "^(?:请?帮我|麻烦你?|记得|记得要|到点|准时|拜托)?[\\s，,]*"
                    + "(?:提醒我|提醒|叫我|喊我|通知我)[\\s，,：:的]*");

    /** 正文结尾要剥掉的语气词/客套话 */
    private static final Pattern TRAILING_FILLER = Pattern.compile(
            "[\\s，,。.！!？?~哦呀呢吧啦哟哈哈]*"
                    + "(?:谢谢啦|谢谢|辛苦了|麻烦了|拜托了|拜托)?"
                    + "[\\s，,。.！!？?~哦呀呢吧啦哟哈]*$");

    /** content 为空时的兜底正文 */
    public static final String DEFAULT_CONTENT = "到时间啦";

    /**
     * @param raw 完整原始消息，如"明早八点叫我起床"（无需先剥指令词）
     * @param now 当前时间（注入以便单测）
     * @return 解析结果；raw 中找不到任何可识别的时间表达时返回 null
     */
    public static Parsed parse(String raw, LocalDateTime now) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.trim();

        LocalDateTime at = null;
        String matched = null;

        Matcher rm = RELATIVE.matcher(text);
        if (rm.find()) {
            at = relative(rm, now);
            matched = rm.group();
        }
        if (at == null) {
            Matcher am = ABSOLUTE.matcher(text);
            if (am.find()) {
                at = absolute(am, now);
                matched = am.group();
            }
        }
        if (at == null || matched == null) return null;

        return new Parsed(at, extractContent(text, matched));
    }

    /** 相对时间 → 绝对时刻 */
    private static LocalDateTime relative(Matcher m, LocalDateTime now) {
        String numPart = m.group(1);
        String unit = m.group(2);

        LocalDateTime at;
        switch (unit) {
            case "分钟" -> {
                if (!isPlainNum(numPart)) return null; // 半分钟/一个半小时后不合法
                at = now.plusMinutes(cnToInt(numPart));
            }
            case "小时" -> {
                double h = switch (numPart) {
                    case "一个半" -> 1.5;
                    case "半" -> 0.5;
                    default -> cnToInt(numPart);
                };
                if (h < 0) return null;
                at = now.plusMinutes((long) (h * 60));
            }
            case "天" -> {
                if (!isPlainNum(numPart)) return null; // 半天太含糊，不解析
                int d = cnToInt(numPart);
                if (d < 0) return null;
                at = now.plusDays(d);
            }
            default -> {
                return null;
            }
        }
        return at;
    }

    private static boolean isPlainNum(String s) {
        return !"一个半".equals(s) && !"半".equals(s);
    }

    /** 绝对时间 → 绝对时刻；无日期前缀且时间已过则顺延明天 */
    private static LocalDateTime absolute(Matcher m, LocalDateTime now) {
        String datePrefix = m.group(1);
        String period = m.group(2);
        int hour = cnToInt(m.group(3));
        if (hour < 0 || hour > 23) return null;

        int minute = 0;
        if (m.group(4) != null) {
            switch (m.group(4)) {
                case "半" -> minute = 30;
                case "一刻" -> minute = 15;
                case "二刻", "两刻" -> minute = 30;
                case "三刻" -> minute = 45;
                default -> {
                    minute = cnToInt(m.group(5));
                    if (minute < 0 || minute > 59) return null;
                }
            }
        }

        // 时段折算：下午/晚上 X点 → X+12（X<12 时）；"今晚8点"没说时段也按晚上算
        if ((("下午".equals(period) || "晚上".equals(period)) || "今晚".equals(datePrefix)) && hour < 12) {
            hour += 12;
        }

        LocalDateTime at = now.toLocalDate().atTime(hour, minute);
        switch (datePrefix == null ? "" : datePrefix) {
            case "明天", "明早", "明晚" -> at = at.plusDays(1);
            case "后天" -> at = at.plusDays(2);
            default -> {
                // 今天/今晚/无前缀：保持今天
            }
        }
        // 无日期前缀（或"今天"）且已经过了 → 明天这个点
        if ((datePrefix == null || "今天".equals(datePrefix)) && !at.isAfter(now)) {
            at = at.plusDays(1);
        }
        return at;
    }

    /** 原文去掉时间词，再剥头尾指令/语气词，剩下的就是提醒正文 */
    private static String extractContent(String text, String timeExpr) {
        String content = text.replace(timeExpr, " ").trim();
        content = LEADING_FILLER.matcher(content).replaceFirst("").trim();
        content = TRAILING_FILLER.matcher(content).replaceFirst("").trim();
        content = content.replaceAll("\\s{2,}", " ");
        return content;
    }

    /** 中文数字 → int（支持 0~59 口语范围：十=10、二十=20、二十一=21、两=2）；认不出返回 -1 */
    static int cnToInt(String s) {
        if (s.matches("\\d{1,2}")) return Integer.parseInt(s);
        // 规整："两"当"二"
        String t = s.replace("两", "二");
        int tenIdx = t.indexOf('十');
        if (tenIdx < 0) {
            // 无"十"：单个数字 一~九
            return digitOf(t.charAt(0));
        }
        int ten = tenIdx == 0 ? 1 : digitOf(t.charAt(tenIdx - 1));
        int one = tenIdx + 1 < t.length() ? digitOf(t.charAt(tenIdx + 1)) : 0;
        if (ten < 0 || one < 0) return -1;
        return ten * 10 + one;
    }

    private static int digitOf(char c) {
        return switch (c) {
            case '零' -> 0;
            case '一' -> 1;
            case '二' -> 2;
            case '三' -> 3;
            case '四' -> 4;
            case '五' -> 5;
            case '六' -> 6;
            case '七' -> 7;
            case '八' -> 8;
            case '九' -> 9;
            default -> -1;
        };
    }
}
