package com.zh.wechat;

import com.zh.wechat.WeChatMsgParser.WeChatMsg;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * WeChatMsgParser 单元测试（PLAN §13，铁律⑤）：
 * HttpSyncMsg 响应解析、字段防御式解包（裸 / {"str":...} / {"string":...}）、
 * 群聊 sender 拆分、@ 唤醒、自己发的/非文本/坏 JSON 静默丢弃。
 */
class WeChatMsgParserTest {

    private static final String SELF = "wxid_bot";
    private final WeChatMsgParser parser = new WeChatMsgParser(SELF, new String[]{"幽幽", "小幽"});

    @Test
    @DisplayName("标准响应：Data.AddMsgs 数组、包装字段（{\"str\":}/{\"string\":}）解析出私聊文本")
    void standardResponse() {
        String raw = "{\"Code\":200,\"Data\":{\"AddMsgs\":[{"
                + "\"FromUserName\":{\"str\":\"wxid_master\"},"
                + "\"ToUserName\":{\"str\":\"" + SELF + "\"},"
                + "\"MsgType\":1,\"Content\":{\"string\":\"你好呀\"},\"NewMsgId\":1001}]}}";

        List<WeChatMsg> msgs = parser.parse(raw);
        assertEquals(1, msgs.size());
        WeChatMsg m = msgs.get(0);
        assertFalse(m.isGroup());
        assertEquals("wxid_master", m.senderWxid());
        assertEquals("你好呀", m.content());
        assertEquals(1001, m.msgId());
    }

    @Test
    @DisplayName("裸字段形态也能解（协议字段包装与否随版本，防御式兼容）")
    void plainFields() {
        List<WeChatMsg> msgs = parser.parse("{\"Data\":{\"AddMsgs\":[{"
                + "\"FromUserName\":\"wxid_a\",\"ToUserName\":\"" + SELF + "\","
                + "\"MsgType\":1,\"Content\":\"吃了吗\",\"NewMsgId\":1002}]}}");
        assertEquals(1, msgs.size());
        assertEquals("吃了吗", msgs.get(0).content());
    }

    @Test
    @DisplayName("群聊：From 是 @chatroom，content = senderWxid:\\n正文；被 @ 才响应并剥掉 @ 前缀")
    void groupMessage() {
        List<WeChatMsg> msgs = parser.parse("{\"Data\":{\"AddMsgs\":[{"
                + "\"FromUserName\":\"123456@chatroom\",\"ToUserName\":\"" + SELF + "\","
                + "\"MsgType\":1,\"Content\":\"wxid_friend:\\n@幽幽 晚上吃什么\",\"NewMsgId\":1003}]}}");

        assertEquals(1, msgs.size());
        WeChatMsg m = msgs.get(0);
        assertTrue(m.isGroup());
        assertEquals("123456@chatroom", m.fromWxid());
        assertEquals("wxid_friend", m.senderWxid());
        assertEquals("晚上吃什么", m.content());
    }

    @Test
    @DisplayName("过滤：自己发的 / 群聊未被@ / 非文本 / 坏JSON，全部丢弃；私聊不校验收件人（自动学习）")
    void filters() {
        // 自己发的
        assertEquals(0, parser.parse("{\"Data\":{\"AddMsgs\":[{\"FromUserName\":\"" + SELF
                + "\",\"MsgType\":1,\"Content\":\"同步\",\"NewMsgId\":1005}]}}").size());
        // 群聊未被 @
        assertEquals(0, parser.parse("{\"Data\":{\"AddMsgs\":[{\"FromUserName\":\"1@chatroom\","
                + "\"ToUserName\":\"" + SELF + "\",\"MsgType\":1,"
                + "\"Content\":\"wxid_f:\\n随便聊聊\",\"NewMsgId\":1007}]}}").size());
        // 图片消息
        assertEquals(0, parser.parse("{\"Data\":{\"AddMsgs\":[{\"FromUserName\":\"wxid_x\","
                + "\"ToUserName\":\"" + SELF + "\",\"MsgType\":3,\"Content\":\"\",\"NewMsgId\":1008}]}}").size());
        // 坏 JSON / 空
        assertEquals(0, parser.parse("not json").size());
        assertEquals(0, parser.parse("{}").size());
        assertEquals(0, parser.parse("").size());
    }

    @Test
    @DisplayName("私聊不校验收件人：收件人是别名/其他 wxid 也保留，toWxid 记录供自动学习")
    void privateKeepsToWxid() {
        List<WeChatMsg> msgs = parser.parse("{\"Data\":{\"AddMsgs\":[{"
                + "\"FromUserName\":\"wxid_master\",\"ToUserName\":\"example_wxid\","
                + "\"MsgType\":1,\"Content\":\"在吗\",\"NewMsgId\":1009}]}}");
        assertEquals(1, msgs.size());
        assertEquals("example_wxid", msgs.get(0).toWxid());
        assertEquals("wxid_master", msgs.get(0).senderWxid());
    }

    @Test
    @DisplayName("多条消息一次解析；坏条目不影响其余条目")
    void multipleMessages() {
        String raw = "{\"Data\":{\"AddMsgs\":["
                + "{\"FromUserName\":\"wxid_a\",\"ToUserName\":\"" + SELF + "\",\"MsgType\":1,\"Content\":\"第一条\",\"NewMsgId\":1},"
                + "{\"FromUserName\":\"wxid_b\",\"MsgType\":3,\"Content\":\"图片\"},"  // 缺字段 → 丢弃
                + "{\"FromUserName\":\"wxid_c\",\"ToUserName\":\"" + SELF + "\",\"MsgType\":1,\"Content\":\"第二条\",\"NewMsgId\":3}"
                + "]}}";
        List<WeChatMsg> msgs = parser.parse(raw);
        assertEquals(2, msgs.size());
        assertEquals("第一条", msgs.get(0).content());
        assertEquals("第二条", msgs.get(1).content());
    }

    @Test
    @DisplayName("实测形态：Data 直接是消息数组（非 Data.AddMsgs 嵌套）也能解析")
    void dataAsPlainArray() {
        List<WeChatMsg> msgs = parser.parse("{\"Code\":200,\"Data\":[{"
                + "\"FromUserName\":\"wxid_master\",\"ToUserName\":\"wxid_bot\","
                + "\"MsgType\":1,\"Content\":\"直白数组形态\",\"NewMsgId\":1010}]}");
        assertEquals(1, msgs.size());
        assertEquals("直白数组形态", msgs.get(0).content());
        assertEquals("wxid_master", msgs.get(0).senderWxid());
    }

    @Test
    @DisplayName("stripAtPrefix：剥掉开头 @昵称，无空格/无 @ 原样返回")
    void stripAtPrefix() {
        assertEquals("在吗", WeChatMsgParser.stripAtPrefix("@幽幽 在吗"));
        assertEquals("在吗", WeChatMsgParser.stripAtPrefix(" @幽幽 在吗 "));
        assertEquals("@幽幽", WeChatMsgParser.stripAtPrefix("@幽幽"));
        assertEquals("普通文本", WeChatMsgParser.stripAtPrefix("普通文本"));
    }
}
