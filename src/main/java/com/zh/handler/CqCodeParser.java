package com.zh.handler;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * OneBot(CQ) 码 → 可读文本（2026-11-16）。
 * <p>
 * 背景：NapCat 的 {@code raw_message} 里，QQ 表情是
 * {@code [CQ:face,id=11,raw={"faceIndex":11,"faceText":null,...}]} 这种长串 JSON，
 * 图片是 {@code [CQ:image,file=...,url=...]}。原实现把这串原文直接喂给大模型，
 * 既占 Token，模型也读不懂 faceIndex 对应哪个表情——所以"发个表情她只会泛泛回一句"。
 * <p>
 * 本类只做纯文本转换（无 IO、可单测）：表情 → {@code [表情:发怒]}，图片 → {@code [图片]}，
 * 语音 → {@code [语音]}，@ → {@code @QQ}，其余 CQ 码直接丢弃；普通文字与 Unicode emoji 原样保留。
 */
public final class CqCodeParser {

    /** CQ 码形态：[CQ:type,key=value,...]；参数里的 raw JSON 不含 ']'，非贪婪到第一个 ']' 安全 */
    private static final Pattern CQ = Pattern.compile("\\[CQ:([a-zA-Z_]+)((?:,[^\\]]*)?)]");

    /**
     * 新表情的中文名藏在 raw JSON 的 faceText 里（菜汪 / 大怨种 / 玫瑰 这类，2026-12-07）。
     * 旧实现只查数字 id 表，新表情的 id 不在表里 → 模型只看到 [表情:314]，完全不知道是什么。
     */
    private static final Pattern FACE_TEXT = Pattern.compile("\"faceText\"\\s*:\\s*\"([^\"]+)\"");

    /** QQ 经典表情 id → 中文名（OneBot/CQ face id，覆盖常用区间；未收录的回退成 [表情:id]） */
    private static final Map<String, String> FACES = Map.ofEntries(
            Map.entry("0", "惊讶"), Map.entry("1", "撇嘴"), Map.entry("2", "色"), Map.entry("3", "发呆"),
            Map.entry("4", "得意"), Map.entry("5", "流泪"), Map.entry("6", "害羞"), Map.entry("7", "闭嘴"),
            Map.entry("8", "睡"), Map.entry("9", "大哭"), Map.entry("10", "尴尬"), Map.entry("11", "发怒"),
            Map.entry("12", "调皮"), Map.entry("13", "呲牙"), Map.entry("14", "微笑"), Map.entry("15", "难过"),
            Map.entry("16", "酷"), Map.entry("18", "抓狂"), Map.entry("19", "吐"), Map.entry("20", "偷笑"),
            Map.entry("21", "可爱"), Map.entry("22", "白眼"), Map.entry("23", "傲慢"), Map.entry("24", "饥饿"),
            Map.entry("25", "困"), Map.entry("26", "惊恐"), Map.entry("27", "流汗"), Map.entry("28", "憨笑"),
            Map.entry("29", "悠闲"), Map.entry("30", "奋斗"), Map.entry("31", "咒骂"), Map.entry("32", "疑问"),
            Map.entry("33", "嘘"), Map.entry("34", "晕"), Map.entry("35", "折磨"), Map.entry("36", "衰"),
            Map.entry("37", "骷髅"), Map.entry("38", "敲打"), Map.entry("39", "再见"), Map.entry("41", "发抖"),
            Map.entry("42", "爱情"), Map.entry("43", "跳跳"), Map.entry("46", "猪头"), Map.entry("49", "拥抱"),
            Map.entry("53", "蛋糕"), Map.entry("56", "刀"), Map.entry("59", "便便"), Map.entry("60", "咖啡"),
            Map.entry("61", "饭"), Map.entry("63", "玫瑰"), Map.entry("64", "凋谢"), Map.entry("66", "爱心"),
            Map.entry("67", "心碎"), Map.entry("69", "礼物"), Map.entry("74", "太阳"), Map.entry("75", "月亮"),
            Map.entry("76", "赞"), Map.entry("77", "踩"), Map.entry("78", "握手"), Map.entry("79", "胜利"),
            Map.entry("85", "飞吻"), Map.entry("86", "怄火"), Map.entry("89", "西瓜"), Map.entry("96", "冷汗"),
            Map.entry("97", "擦汗"), Map.entry("98", "抠鼻"), Map.entry("99", "鼓掌"), Map.entry("100", "糗大了"),
            Map.entry("101", "坏笑"), Map.entry("102", "左哼哼"), Map.entry("103", "右哼哼"), Map.entry("104", "哈欠"),
            Map.entry("105", "鄙视"), Map.entry("106", "委屈"), Map.entry("107", "快哭了"), Map.entry("108", "阴险"),
            Map.entry("109", "亲亲"), Map.entry("110", "吓"), Map.entry("111", "可怜"), Map.entry("112", "菜刀"),
            Map.entry("113", "啤酒"), Map.entry("114", "篮球"), Map.entry("115", "乒乓"), Map.entry("118", "抱拳"),
            Map.entry("119", "勾引"), Map.entry("120", "拳头"), Map.entry("121", "差劲"), Map.entry("122", "爱你"),
            Map.entry("123", "NO"), Map.entry("124", "OK"), Map.entry("125", "转圈"), Map.entry("126", "磕头"),
            Map.entry("127", "回头"), Map.entry("128", "跳绳"), Map.entry("129", "挥手"), Map.entry("130", "激动"),
            Map.entry("131", "街舞"), Map.entry("132", "献吻"), Map.entry("133", "左太极"), Map.entry("134", "右太极"),
            Map.entry("161", "开心"), Map.entry("162", "关心"), Map.entry("163", "咦"), Map.entry("164", "呲牙"),
            Map.entry("165", "啊"), Map.entry("166", "哎呀"), Map.entry("167", "见钱眼开"), Map.entry("168", "不是"),
            Map.entry("169", "比心"), Map.entry("170", "好的"), Map.entry("171", "加油"), Map.entry("172", "囧"),
            Map.entry("173", "点赞"), Map.entry("174", "抱大腿"), Map.entry("175", "比心"), Map.entry("176", "庆祝"),
            Map.entry("177", "冷笑"), Map.entry("178", "无奈"), Map.entry("179", "托腮"), Map.entry("180", "调皮"),
            Map.entry("181", "大笑"), Map.entry("182", "笑哭"), Map.entry("183", "赞"), Map.entry("184", "踩"),
            Map.entry("185", "握手")
    );

    private CqCodeParser() {
    }

    /**
     * 把 OneBot raw_message 转成给模型看的纯文本。
     * 纯 CQ 消息也有可读占位（[图片]/[表情:xx]/[语音]），不会变成空串。
     */
    public static String toPlainText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        Matcher m = CQ.matcher(raw);
        StringBuilder sb = new StringBuilder(raw.length());
        int last = 0;
        while (m.find()) {
            sb.append(raw, last, m.start());
            sb.append(render(m.group(1), m.group(2)));
            last = m.end();
        }
        sb.append(raw.substring(last));
        return sb.toString().replaceAll("\\s+", " ").trim();
    }

    /** 单个 CQ 段的可读形态 */
    private static String render(String type, String params) {
        switch (type) {
            case "face": {
                // 优先用新表情自带的中文名；没有才回退到旧的数字 id 表
                String label = faceText(params);
                if (!label.isEmpty()) {
                    return "[表情:" + label + "]";
                }
                String id = param(params, "id");
                String name = FACES.get(id);
                return name != null ? "[表情:" + name + "]" : "[表情" + (id.isEmpty() ? "" : ":" + id) + "]";
            }
            case "mface": {
                String label = faceText(params);
                if (label.isEmpty()) {
                    label = param(params, "text");
                }
                return label.isEmpty() ? "[表情包]" : "[表情包:" + label + "]";
            }
            case "image":
                return "[图片]";
            case "record":
                return "[语音]";
            case "video":
                return "[视频]";
            case "file":
                return "[文件]";
            case "at": {
                String qq = param(params, "qq");
                return qq.isEmpty() ? "@某人" : "@" + qq;
            }
            case "shake":
                return "[窗口抖动]";
            case "dice":
                return "[骰子]";
            case "rps":
                return "[猜拳]";
            case "poke":
                return "[戳一戳]";
            default:
                // reply / json / xml / markdown 等：对聊天语义无帮助，直接丢弃
                return "";
        }
    }

    /** 取 CQ 参数（只用于 face.id / at.qq / mface.text，够用；不解析嵌套 JSON） */
    private static String param(String params, String key) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        for (String part : params.split(",")) {
            int eq = part.indexOf('=');
            if (eq > 0 && key.equals(part.substring(0, eq).trim())) {
                return part.substring(eq + 1).trim();
            }
        }
        return "";
    }

    /** 从 raw JSON 里取 faceText（新表情的中文名） */
    private static String faceText(String params) {
        if (params == null || params.isEmpty()) {
            return "";
        }
        Matcher m = FACE_TEXT.matcher(params);
        return m.find() ? m.group(1) : "";
    }
}
