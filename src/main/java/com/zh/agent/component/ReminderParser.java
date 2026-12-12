package com.zh.agent.component;

import java.time.LocalDateTime;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从自然语言里解析提醒时间。
 *
 * <p>绝对时间与相对时间分开解析，且只接受能确定的表达：含糊说法（如「半天后」）
 * 直接返回空，让调用方回落给模型追问，而不是猜一个时间写进提醒。
 */
public final class ReminderParser {

    private ReminderParser() {
    }

    public record Parsed(LocalDateTime remindAt, String content) {
    }

    private static final String CN_NUM = "(?:[零一二两三四五六七八九十]+|\\d{1,2})";

    private static final Pattern RELATIVE = Pattern.compile(
            "(一个半|" + CN_NUM + "|半)\\s*个?\\s*(分钟|小时|天)\\s*(之?后|以后)");

    private static final Pattern ABSOLUTE = Pattern.compile(
            "(今天|明天|后天|今晚|明早|明晚)?\\s*(凌晨|早上|早晨|上午|中午|下午|晚上)?\\s*"
                    + "([零一二两三四五六七八九十]+|\\d{1,2})\\s*[:：点时]\\s*"
                    + "(半|[一二三]刻|([零一二两三四五六七八九十]+|\\d{1,2}))?\\s*分?整?");

    private static final Pattern LEADING_FILLER = Pattern.compile(
            "^(?:请?帮我|麻烦你?|记得|记得要|到点|准时|拜托)?[\\s，,]*"
                    + "(?:提醒我|提醒|叫我|喊我|通知我)[\\s，,：:的]*");

    private static final Pattern TRAILING_FILLER = Pattern.compile(
            "[\\s，,。.！!？?~哦呀呢吧啦哟哈哈]*"
                    + "(?:谢谢啦|谢谢|辛苦了|麻烦了|拜托了|拜托)?"
                    + "[\\s，,。.！!？?~哦呀呢吧啦哟哈]*$");

    public static final String DEFAULT_CONTENT = "到时间啦";

    public static Parsed parse(String raw, LocalDateTime now) {
        if (raw == null || raw.isBlank()) return null;
        String text = raw.trim();

        LocalDateTime at = null;
        String matched = null;

        // 先试相对时间：「三个小时后」里的「三」也会被绝对时间规则命中，
        // 顺序反过来就会把三小时后解析成三点。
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

    private static LocalDateTime relative(Matcher m, LocalDateTime now) {
        String numPart = m.group(1);
        String unit = m.group(2);

        LocalDateTime at;
        switch (unit) {
            case "分钟" -> {
                if (!isPlainNum(numPart)) return null;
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
                if (!isPlainNum(numPart)) return null;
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

        // 说了下午/晚上却只报个位数小时，按 12 小时制补正：「下午3点」要落到 15 点。
        if ((("下午".equals(period) || "晚上".equals(period)) || "今晚".equals(datePrefix)) && hour < 12) {
            hour += 12;
        }

        LocalDateTime at = now.toLocalDate().atTime(hour, minute);
        switch (datePrefix == null ? "" : datePrefix) {
            case "明天", "明早", "明晚" -> at = at.plusDays(1);
            case "后天" -> at = at.plusDays(2);
            default -> {

            }
        }

        // 只说「8 点」而今天 8 点已经过了，就按明天算：
        // 用户不会想设一个已经过去的提醒，退回「时间无效」又太生硬。
        if ((datePrefix == null || "今天".equals(datePrefix)) && !at.isAfter(now)) {
            at = at.plusDays(1);
        }
        return at;
    }

    private static String extractContent(String text, String timeExpr) {
        // 时间表达和「提醒我/谢谢啦」这类客套话都要剥掉，剩下的才是提醒正文；
        // 只做首尾匹配，避免把正文中间出现的「谢谢」也削掉。
        String content = text.replace(timeExpr, " ").trim();
        content = LEADING_FILLER.matcher(content).replaceFirst("").trim();
        content = TRAILING_FILLER.matcher(content).replaceFirst("").trim();
        content = content.replaceAll("\\s{2,}", " ");
        return content;
    }

    static int cnToInt(String s) {
        if (s.matches("\\d{1,2}")) return Integer.parseInt(s);

        String t = s.replace("两", "二");
        int tenIdx = t.indexOf('十');
        if (tenIdx < 0) {
            // 「八」这种单个汉字，只取第一位；多字又无「十」说明是没见过的写法，返回 -1 交给上层拒掉。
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
