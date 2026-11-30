package com.zh.wechat;

import com.zh.config.QQBotProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.Map;

/**
 * 微信协议端的回调入口。
 */
@Slf4j
@RestController
@RequestMapping("/api/wechat")
@RequiredArgsConstructor
public class WeChatController {

    private final WeChatClient weChatClient;
    private final QQBotProperties bot;

    @PostMapping("/login/start")
    public Map<String, Object> loginStart() {
        Map<String, Object> resp = new HashMap<>();
        try {
            if (!bot.isWechatEnabled()) {
                resp.put("success", false);
                resp.put("msg", "请先在配置里打开 wechatEnabled 并保存");
                return resp;
            }
            if (bot.getWechatAdminKey().isBlank()) {
                resp.put("success", false);
                resp.put("msg", "请先填 wechatAdminKey（WeChatPadPro setting.json 里的 adminKey）并保存");
                return resp;
            }
            if (bot.getWechatToken().isBlank() && weChatClient.fetchToken().isBlank()) {
                resp.put("success", false);
                resp.put("msg", "生成 token 失败：" + weChatClient.lastError());
                return resp;
            }
            com.fasterxml.jackson.databind.node.ObjectNode data = weChatClient.loginQrCode();
            if (data == null) {
                resp.put("success", false);
                resp.put("msg", weChatClient.lastError());
                return resp;
            }
            resp.put("success", true);
            resp.put("token", bot.getWechatToken());

            resp.put("qrUrl", firstNonBlank(WeChatMsgParser.str(data, "QrCodeUrl"), WeChatMsgParser.str(data, "QrLink")));
            resp.put("qrBase64", firstNonBlank(WeChatMsgParser.str(data, "qrCodeBase64"), WeChatMsgParser.str(data, "QrCodeBase64")));
            resp.put("uuid", firstNonBlank(WeChatMsgParser.str(data, "Key"), WeChatMsgParser.str(data, "Uuid")));
        } catch (Exception e) {
            resp.put("success", false);
            resp.put("msg", "登录启动失败：" + e.getMessage());
        }
        return resp;
    }

    @PostMapping("/login/check")
    public Map<String, Object> loginCheck() {
        Map<String, Object> resp = new HashMap<>();
        try {
            com.fasterxml.jackson.databind.node.ObjectNode data = weChatClient.checkLoginStatus();
            if (data == null) {
                resp.put("success", false);
                resp.put("msg", weChatClient.lastError());
                return resp;
            }
            int code = data.path("Code").asInt(data.path("code").asInt(-1));
            int state = data.path("Data").path("state").asInt(-1);
            resp.put("success", true);
            resp.put("code", code);
            resp.put("state", state);
            resp.put("selfWxid", bot.getWechatSelfWxid());
            if (code == 300) {
                resp.put("msg", "二维码已过期或会话不存在，请重新点【获取登录二维码】");
                return resp;
            }
            if (state == 4) {

                boolean ok = weChatClient.verifyLoggedIn();
                resp.put("msg", ok
                        ? "✅ 登录成功（已复核在线状态）！点下方保存把 token/自身 wxid 写进配置，然后给 bot 发消息测试"
                        : "state=4 但资料接口复核未通过，可能还在初始化，几秒后会自动再查");
                resp.put("verified", ok);
                return resp;
            }
            resp.put("msg", switch (state) {
                case 0 -> "⏳ 等待扫码…（用手机微信扫页面上的二维码）";
                case 1 -> "📱 已扫码！请在手机上点【确认登录】（这步之前卡住过）";
                case 2 -> "👌 手机已确认，登录初始化中…";
                case 3 -> "🔄 登录中…";
                case -1 -> "状态未知（Code=" + code + "），继续观察…";
                default -> "状态 " + state + "，继续观察…";
            });
        } catch (Exception e) {
            resp.put("success", false);
            resp.put("msg", "查询异常：" + e.getMessage());
        }
        return resp;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b == null ? "" : b);
    }
}
