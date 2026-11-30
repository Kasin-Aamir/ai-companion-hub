package com.zh.wechat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.zh.config.QQBotProperties;
import lombok.extern.slf4j.Slf4j;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.springframework.stereotype.Component;

import java.util.concurrent.TimeUnit;

/**
 * 微信协议端的 HTTP 客户端。
 */
@Slf4j
@Component
public class WeChatClient {

    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build();
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    private volatile String lastError = "";

    public WeChatClient(QQBotProperties bot) {
        this.bot = bot;
    }

    public synchronized String lastError() {
        return lastError;
    }

    private String token() {
        if (!bot.isWechatEnabled()) {
            return "";
        }
        String t = bot.getWechatToken();
        if (!t.isBlank()) {
            return t;
        }
        if (!bot.getWechatAdminKey().isBlank()) {
            return fetchToken();
        }
        return "";
    }

    private void setLastError(String msg) {
        this.lastError = msg == null ? "" : msg;
    }

    public boolean isReady() {
        return bot.isWechatEnabled() && !token().isBlank();
    }

    public String fetchToken() {
        ObjectNode body = mapper.createObjectNode();
        body.put("Count", 1);
        body.put("Days", 365);
        ObjectNode resp = post("admin/GenAuthKey1", bot.getWechatAdminKey(), body);
        if (resp == null) {
            return "";
        }
        String token = extractToken(resp);
        if (token.isBlank()) {
            setLastError("生成 token 失败：" + resp);
            log.warn("WeChatPadPro 生成 token 失败 resp={}", resp);
            return "";
        }
        bot.setWechatToken(token);
        log.info("WeChatPadPro token 已生成并回填配置");
        setLastError("");
        return token;
    }

    private static String extractToken(ObjectNode resp) {
        JsonNode data = resp.path("Data");
        if (data.isArray() && data.size() > 0) {
            JsonNode first = data.get(0);
            if (first.isTextual() && !first.asText("").isBlank()) {
                return first.asText();
            }
            for (String f : new String[]{"Key", "AuthKey", "Token"}) {
                if (first.hasNonNull(f) && !first.path(f).asText("").isBlank()) {
                    return first.path(f).asText();
                }
            }
        }
        if (data.isObject()) {

            for (String f : new String[]{"authKeys", "AuthKeys", "keys"}) {
                JsonNode arr = data.path(f);
                if (arr.isArray() && arr.size() > 0 && arr.get(0).isTextual()
                        && !arr.get(0).asText("").isBlank()) {
                    return arr.get(0).asText();
                }
            }
            for (String f : new String[]{"Key", "AuthKey", "Token"}) {
                if (data.hasNonNull(f) && !data.path(f).asText("").isBlank()) {
                    return data.path(f).asText();
                }
            }
        }
        if (data.isTextual() && !data.asText("").isBlank()) {
            return data.asText();
        }
        return "";
    }

    public ObjectNode loginQrCode() {
        ObjectNode body = mapper.createObjectNode();
        body.put("Proxy", "");
        ObjectNode resp = post("login/GetLoginQrCodeNew", token(), body);
        ObjectNode data = resp == null ? null : asObject(resp.path("Data"));
        if (data == null) {
            setLastError(resp == null ? "WeChatPadPro 服务不可达（检查 wechatApiUrl/容器状态）"
                    : "获取二维码失败：" + resp);
            log.warn("获取登录二维码失败: {}", lastError());
        } else {
            setLastError("");
        }
        return data;
    }

    public ObjectNode checkLoginStatus() {
        ObjectNode resp = get("login/CheckLoginStatus", token());
        if (resp == null) {
            setLastError("WeChatPadPro 服务不可达（检查 wechatApiUrl/容器状态）");
        } else {
            setLastError("");

            String wxid = findWxid(resp);
            if (!wxid.isBlank() && bot.getWechatSelfWxid().isBlank()) {
                bot.setWechatSelfWxid(wxid);
                log.info("已从登录状态回填 wechatSelfWxid={}", wxid);
            }
        }
        return resp;
    }

    private static String findWxid(JsonNode node) {
        for (String f : new String[]{"Wxid", "wxid", "UserName", "username"}) {
            JsonNode n = node.path(f);
            if (n.isTextual() && !n.asText("").isBlank()) {
                return n.asText();
            }
            JsonNode inData = node.path("Data").path(f);
            if (inData.isTextual() && !inData.asText("").isBlank()) {
                return inData.asText();
            }
        }
        return "";
    }

    public boolean verifyLoggedIn() {
        ObjectNode resp = get("user/GetProfile", token());
        if (resp == null) {
            return false;
        }
        int code = resp.path("Code").asInt(resp.path("code").asInt(-1));
        if (code != 200) {
            log.warn("登录复核未通过 Code={} Text={}", code, resp.path("Text").asText(""));
            return false;
        }
        String wxid = findWxid(resp);
        if (!wxid.isBlank() && bot.getWechatSelfWxid().isBlank()) {
            bot.setWechatSelfWxid(wxid);
            log.info("已从登录资料回填 wechatSelfWxid={}", wxid);
        }
        return true;
    }

    public boolean sendText(String toWxid, String content) {
        if (!isReady() || toWxid == null || toWxid.isBlank() || content == null || content.isBlank()) {
            return false;
        }
        ObjectNode item = mapper.createObjectNode();
        item.put("ToUserName", toWxid);
        item.put("MsgType", 1);
        item.put("TextContent", content);
        ObjectNode body = mapper.createObjectNode();
        body.putArray("MsgItem").add(item);
        ObjectNode resp = post("message/SendTextMessage", token(), body);
        boolean ok = resp != null && resp.path("Code").asInt(resp.path("code").asInt(-1)) == 200;
        if (ok) {
            log.info("微信消息已发送 to={} content={}", toWxid, abbreviate(content));
        } else {
            log.warn("微信消息发送失败 to={} resp={}", toWxid, resp);
        }
        return ok;
    }

    public boolean postMoment(String content) {
        if (!isReady() || content == null || content.isBlank()) {
            return false;
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("Content", content);
        body.put("ContentStyle", 1);
        ObjectNode resp = post("sns/SendFriendCircle", token(), body);
        boolean ok = resp != null && resp.path("Code").asInt(resp.path("code").asInt(-1)) == 200;
        if (ok) {
            log.info("朋友圈已发表 content={}", abbreviate(content));
        } else {
            log.warn("朋友圈发表失败 resp={}", resp);
        }
        return ok;
    }

    private ObjectNode post(String path, String key, ObjectNode body) {
        return call("POST", path, key, body);
    }

    private ObjectNode get(String path, String key) {
        return call("GET", path, key, null);
    }

    private ObjectNode call(String method, String path, String key, ObjectNode body) {
        if (!bot.isWechatEnabled()) {
            return null;
        }
        String base = bot.getWechatApiUrl();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String url = base + "/" + path
                + (key == null || key.isBlank() ? "" : "?key=" + key);
        try {
            Request.Builder builder = new Request.Builder().url(url);
            if ("GET".equals(method)) {
                builder.get();
            } else {
                builder.post(RequestBody.create(body == null ? "{}" : body.toString(), JSON));
            }
            try (Response resp = http.newCall(builder.build()).execute()) {
                if (!resp.isSuccessful() || resp.body() == null) {
                    log.warn("WeChatPadPro {} HTTP {}", path, resp.code());
                    return null;
                }
                return (ObjectNode) mapper.readTree(resp.body().string());
            }
        } catch (Exception e) {
            log.warn("WeChatPadPro {} 调用异常（降级）: {}", path, e.getMessage());
            return null;
        }
    }

    private static String abbreviate(String s) {
        return s.length() <= 80 ? s : s.substring(0, 80) + "...";
    }

    private static ObjectNode asObject(JsonNode n) {
        return n.isObject() ? (ObjectNode) n : null;
    }
}
