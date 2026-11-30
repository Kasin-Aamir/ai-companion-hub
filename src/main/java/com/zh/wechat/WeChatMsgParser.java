package com.zh.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * 微信消息的解析。
 *
 * <p>区分群聊后缀与被 @ 的情况，是因为群聊里只应响应明确指向机器人的消息，
 * 避免刷屏。
 */
public class WeChatMsgParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static final String CHATROOM_SUFFIX = "@chatroom";

    public record WeChatMsg(long msgId, String fromWxid, String senderWxid, String toWxid, String content,
                            boolean isGroup, boolean atBot) {
    }

    private final String selfWxid;

    private final String[] groupKeywords;

    public WeChatMsgParser(String selfWxid, String[] groupKeywords) {
        this.selfWxid = selfWxid == null ? "" : selfWxid.trim();
        this.groupKeywords = groupKeywords == null ? new String[0] : groupKeywords;
    }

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
                msgs = data;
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

        }
        return out;
    }

    private WeChatMsg parseOne(JsonNode data) {
        try {
            int msgType = data.path("MsgType").asInt(0);
            if (msgType != 1) {
                return null;
            }
            String from = str(data, "FromUserName");
            String to = str(data, "ToUserName");
            String content = str(data, "Content");
            if (from.isBlank() || content.isBlank()) {
                return null;
            }
            if (isSelf(from)) {
                return null;
            }
            long msgId = data.path("NewMsgId").asLong(data.path("MsgId").asLong(0));

            boolean group = from.endsWith(CHATROOM_SUFFIX);
            String sender = from;
            if (group) {

                int sep = content.indexOf(":\n");
                if (sep > 0) {
                    sender = content.substring(0, sep);
                    content = content.substring(sep + 2);
                }

                if (!isAtBot(content)) {
                    return null;
                }
            }

            content = stripAtPrefix(content);
            return new WeChatMsg(msgId, from, sender, to, content, group, group);
        } catch (Exception e) {
            return null;
        }
    }

    private boolean isAtBot(String content) {
        for (String kw : groupKeywords) {
            if (kw != null && !kw.isBlank() && content.contains("@" + kw.trim())) {
                return true;
            }
        }
        return false;
    }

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
