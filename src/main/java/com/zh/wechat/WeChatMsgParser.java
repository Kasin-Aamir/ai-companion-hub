package com.zh.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * WeChatPadPro 同步消息解析器（PLAN §13，纯逻辑类配 {@code WeChatMsgParserTest}）。
 * <p>
 * 解析 {@code /message/HttpSyncMsg} 的响应，取出文本消息列表。协议字段沿用微信
 * protobuf-JSON 风格，字符串字段可能是裸值也可能被包装成 {@code {"str": ...}} /
 * {@code {"string": ...}}，统一做防御式解包（铁律：宁可少回复，不可解析炸了）。
 * <p>
 * 群消息约定（微信协议通用）：From 是 {@code xxx@chatroom}，content 形如
 * {@code "发送者wxid:消息正文"}（冒号+换行分隔）。
 * <p>
 * 2026-11-03 由 Gewechat 回调解析器平移改造（响应外层从回调 JSON 变为
 * {@code {Code, Data:{AddMsgs:[...]}}}），解包/群聊/@ 判定逻辑不变。
 */
public class WeChatMsgParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 群聊后缀（微信协议约定） */
    public static final String CHATROOM_SUFFIX = "@chatroom";

    /** 解析结果：单条文本消息（toWxid=接收方，供 selfWxid 自动学习） */
    public record WeChatMsg(long msgId, String fromWxid, String senderWxid, String toWxid, String content,
                            boolean isGroup, boolean atBot) {
    }

    /** 当前登录的 bot 自身 wxid，用于过滤自己发的消息与群聊 @ 判定 */
    private final String selfWxid;
    /** 群聊唤醒词（复用 QQ 的 groupTriggerKeywords），内容包含 @词 才响应 */
    private final String[] groupKeywords;

    public WeChatMsgParser(String selfWxid, String[] groupKeywords) {
        this.selfWxid = selfWxid == null ? "" : selfWxid.trim();
        this.groupKeywords = groupKeywords == null ? new String[0] : groupKeywords;
    }

    /**
     * 解析一次 HttpSyncMsg 响应，返回其中的文本消息列表。
     * 结构防御式兼容（2026-11-03 实测 Data 直接是数组）：{@code Data:[...]}（实测形态）/
     * {@code Data.AddMsgs:[...]} / 顶层 {@code AddMsgs:[...]}；空响应/坏 JSON 返回空列表。
     */
    public List<WeChatMsg> parse(String raw) {
        List<WeChatMsg> out = new ArrayList<>();
        try {
            JsonNode root = MAPPER.readTree(raw);
            if (root == null || !root.isObject()) {
                return out;
            }
            JsonNode data = root.path("Data");
            JsonNode msgs;
            if (data.isArray()) {
                msgs = data; // 实测形态：Data 直接是消息数组
            } else if (data.isObject() && data.path("AddMsgs").isArray()) {
                msgs = data.path("AddMsgs");
            } else if (root.path("AddMsgs").isArray()) {
                msgs = root.path("AddMsgs");
            } else {
                return out;
            }
            for (JsonNode msg : msgs) {
                WeChatMsg m = parseOne(msg);
                if (m != null) {
                    out.add(m);
                }
            }
        } catch (Exception ignored) {
            // 坏 JSON 一律返回已解析部分（降级死命令）
        }
        return out;
    }

    /** 解析单条消息：非文本/自己发的/群聊未被 @ 返回 null。
     *  私聊不再校验收件人（2026-11-03）：用户常把微信号别名填进 selfWxid，硬匹配会把消息全丢；
     *  改为记录 toWxid 由 Service 自动学习修正。 */
    private WeChatMsg parseOne(JsonNode data) {
        try {
            int msgType = data.path("MsgType").asInt(0);
            if (msgType != 1) {
                return null; // v1 只处理文本（1=文本）
            }
            String from = str(data, "FromUserName");
            String to = str(data, "ToUserName");
            String content = str(data, "Content");
            if (from.isBlank() || content.isBlank()) {
                return null;
            }
            if (isSelf(from)) {
                return null; // 自己发的（同步回来的），忽略
            }
            long msgId = data.path("NewMsgId").asLong(data.path("MsgId").asLong(0));

            boolean group = from.endsWith(CHATROOM_SUFFIX);
            String sender = from;
            if (group) {
                // 群消息 content = "senderWxid:正文"（冒号 + 换行）；找不到分隔符就整条当作正文
                int sep = content.indexOf(":\n");
                if (sep > 0) {
                    sender = content.substring(0, sep);
                    content = content.substring(sep + 2);
                }
                // 群聊只响应被 @ 的时候（唤醒词出现在 @ 后缀里）
                if (!isAtBot(content)) {
                    return null;
                }
            }

            // 剥掉群聊 @ 前缀（"@幽幽 " 之类），给 AI 干净的输入
            content = stripAtPrefix(content);
            return new WeChatMsg(msgId, from, sender, to, content, group, group);
        } catch (Exception e) {
            return null;
        }
    }

    /** @ 判定：content 含 "@唤醒词" 即视为被点名（群聊场景） */
    private boolean isAtBot(String content) {
        for (String kw : groupKeywords) {
            if (kw != null && !kw.isBlank() && content.contains("@" + kw.trim())) {
                return true;
            }
        }
        return false;
    }

    /** 剥掉开头的 "@昵称 "（第一个空格前都是被 @ 的昵称），剥不动原样返回 */
    static String stripAtPrefix(String content) {
        String t = content.trim();
        if (t.startsWith("@")) {
            int sp = t.indexOf(' ');
            if (sp > 1) {
                return t.substring(sp + 1).trim();
            }
        }
        return t;
    }

    /** 防御式字符串解包：裸字符串 / {"str": x} / {"string": x} 三种形态都认 */
    static String str(JsonNode data, String field) {
        JsonNode n = data.path(field);
        if (n.isMissingNode() || n.isNull()) {
            return "";
        }
        if (n.isObject()) {
            JsonNode s = n.path("str");
            if (s.isTextual()) {
                return s.asText();
            }
            s = n.path("string");
            return s.isTextual() ? s.asText("") : "";
        }
        return n.asText("");
    }

    private boolean isSelf(String wxid) {
        return !selfWxid.isEmpty() && selfWxid.equals(wxid.trim());
    }
}
