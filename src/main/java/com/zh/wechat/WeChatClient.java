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
 * WeChatPadPro HTTP 客户端（PLAN §13，2026-11-03 由 Gewechat 迁移）。
 * <p>
 * 为什么弃用 Gewechat：框架方远程"设备库"服务失效（创建设备 500，社区 issue #286 无解），新设备无法登录。
 * WeChatPadPro（iPad 协议，自部署，Swagger 实测核实）：
 * <ul>
 *   <li>鉴权：每个接口 {@code ?key=<token>}；token 用 adminKey 调 {@code /admin/GenAuthKey1} 生成（一台设备一个 token）；</li>
 *   <li>登录：{@code /login/GetLoginQrCodeNew} → 扫码 → 轮询 {@code /login/CheckLoginStatus}；</li>
 *   <li>收消息：{@code /message/HttpSyncMsg} HTTP 轮询（无需回调地址，部署零内网穿透负担）；</li>
 *   <li>发消息：{@code /message/SendTextMessage}（MsgItem 数组）；</li>
 *   <li>朋友圈：{@code /sns/SendFriendCircle}。</li>
 * </ul>
 * 降级死命令：任何网络/解析异常记 warn 返回 null/false，绝不抛出影响主流程；
 * {@code wechatEnabled=false} 时所有方法直接短路。
 * 失败原因通过 {@link #lastError()} 透传给后台界面展示。
 */
@Slf4j
@Component
public class WeChatClient {

    private final QQBotProperties bot;
    private final ObjectMapper mapper = new ObjectMapper();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS) // HttpSyncMsg 长轮询可能挂住，放宽读超时
            .build();
    private static final MediaType JSON = MediaType.parse("application/json; charset=utf-8");

    /** 最近一次调用失败的原因（给后台界面展示） */
    private volatile String lastError = "";

    public WeChatClient(QQBotProperties bot) {
        this.bot = bot;
    }

    public synchronized String lastError() {
        return lastError;
    }

    /** token 惰性获取：留空且有 adminKey 时自动生成一次，失败下次调用重试（value 失效可自愈） */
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

    /** token 是否可用（disabled 视为不可用） */
    public boolean isReady() {
        return bot.isWechatEnabled() && !token().isBlank();
    }

    /* ---------- token 与登录 ---------- */

    /**
     * 用 adminKey 生成设备授权 token（{@code /admin/GenAuthKey1}，Count=1 Days=365）。
     * 成功回填配置并返回 token。
     */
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
            log.warn("💬 WeChatPadPro 生成 token 失败 resp={}", resp);
            return "";
        }
        bot.setWechatToken(token);
        log.info("💬 WeChatPadPro token 已生成并回填配置");
        setLastError("");
        return token;
    }

    /** 从 GenAuthKey1 响应里防御式抠 token：859 实测 Data=["<uuid>"]；861 实测 Data={"authKeys":["<uuid>"]}；
     *  兼容字符串数组/对象数组/对象字段/裸字符串多种形态。 */
    private static String extractToken(ObjectNode resp) {
        JsonNode data = resp.path("Data");
        if (data.isArray() && data.size() > 0) {
            JsonNode first = data.get(0);
            if (first.isTextual() && !first.asText("").isBlank()) {
                return first.asText(); // 859 形态：{"Data":["<uuid>"],"Text":"AuthKey生成成功"}
            }
            for (String f : new String[]{"Key", "AuthKey", "Token"}) {
                if (first.hasNonNull(f) && !first.path(f).asText("").isBlank()) {
                    return first.path(f).asText();
                }
            }
        }
        if (data.isObject()) {
            // 861 形态：{"Data":{"authKeys":["<uuid>"]}}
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

    /**
     * 获取登录二维码（{@code /login/GetLoginQrCodeNew}）。
     * 返回 data 节点（含二维码链接/base64 与 Uuid，字段名以实际响应为准，原样透传给后台）。
     */
    public ObjectNode loginQrCode() {
        ObjectNode body = mapper.createObjectNode();
        body.put("Proxy", "");
        ObjectNode resp = post("login/GetLoginQrCodeNew", token(), body);
        ObjectNode data = resp == null ? null : asObject(resp.path("Data"));
        if (data == null) {
            setLastError(resp == null ? "WeChatPadPro 服务不可达（检查 wechatApiUrl/容器状态）"
                    : "获取二维码失败：" + resp);
            log.warn("💬 获取登录二维码失败: {}", lastError());
        } else {
            setLastError("");
        }
        return data;
    }

    /**
     * 检测扫码状态（{@code /login/CheckLoginStatus}）。整个响应原样返回，由调用方解读
     * （约定：Code=200 已扫码确认、-3 需要验证码、300 二维码过期）。
     */
    public ObjectNode checkLoginStatus() {
        ObjectNode resp = get("login/CheckLoginStatus", token());
        if (resp == null) {
            setLastError("WeChatPadPro 服务不可达（检查 wechatApiUrl/容器状态）");
        } else {
            setLastError("");
            // 扫码成功后响应里通常带登录账号 wxid，尽力回填
            String wxid = findWxid(resp);
            if (!wxid.isBlank() && bot.getWechatSelfWxid().isBlank()) {
                bot.setWechatSelfWxid(wxid);
                log.info("💬 已从登录状态回填 wechatSelfWxid={}", wxid);
            }
        }
        return resp;
    }

    /** 防御式找响应里的 wxid 字段 */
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

    /**
     * 登录复核：调 {@code user/GetProfile}，能查到资料=真的在线（2026-11-03 实测：
     * state 走完不代表会话建立成功，Code=300"该账号需要重新登录"必须拦在前面）。
     * 复核成功时顺带回填 selfWxid。
     */
    public boolean verifyLoggedIn() {
        ObjectNode resp = get("user/GetProfile", token());
        if (resp == null) {
            return false;
        }
        int code = resp.path("Code").asInt(resp.path("code").asInt(-1));
        if (code != 200) {
            log.warn("💬 登录复核未通过 Code={} Text={}", code, resp.path("Text").asText(""));
            return false;
        }
        String wxid = findWxid(resp);
        if (!wxid.isBlank() && bot.getWechatSelfWxid().isBlank()) {
            bot.setWechatSelfWxid(wxid);
            log.info("💬 已从登录资料回填 wechatSelfWxid={}", wxid);
        }
        return true;
    }

    /* ---------- 发送 ---------- */

    /** 发文本消息。成功 true；连接/参数失败 false（调用方降级） */
    public boolean sendText(String toWxid, String content) {
        if (!isReady() || toWxid == null || toWxid.isBlank() || content == null || content.isBlank()) {
            return false;
        }
        ObjectNode item = mapper.createObjectNode();
        item.put("ToUserName", toWxid);
        item.put("MsgType", 1); // 1 Text 2 Image
        item.put("TextContent", content);
        ObjectNode body = mapper.createObjectNode();
        body.putArray("MsgItem").add(item);
        ObjectNode resp = post("message/SendTextMessage", token(), body);
        boolean ok = resp != null && resp.path("Code").asInt(resp.path("code").asInt(-1)) == 200;
        if (ok) {
            log.info("💬 微信消息已发送 to={} content={}", toWxid, abbreviate(content));
        } else {
            log.warn("💬 微信消息发送失败 to={} resp={}", toWxid, resp);
        }
        return ok;
    }

    /**
     * 发朋友圈（纯文字，ContentStyle=1 纯文字）。
     * 新号需稳定挂机几天再用高风险接口（协议方风控提示），失败按降级处理。
     */
    public boolean postMoment(String content) {
        if (!isReady() || content == null || content.isBlank()) {
            return false;
        }
        ObjectNode body = mapper.createObjectNode();
        body.put("Content", content);
        body.put("ContentStyle", 1); // 纯文字；带图走 UploadFriendCircleImage + MediaList，暂不启用
        ObjectNode resp = post("sns/SendFriendCircle", token(), body);
        boolean ok = resp != null && resp.path("Code").asInt(resp.path("code").asInt(-1)) == 200;
        if (ok) {
            log.info("🌤️ 朋友圈已发表 content={}", abbreviate(content));
        } else {
            log.warn("🌤️ 朋友圈发表失败 resp={}", resp);
        }
        return ok;
    }

    /* ---------- 通用 HTTP ---------- */

    /** 统一 POST（key 作为 query 参数）。任何异常返回 null（降级死命令） */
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
                    log.warn("💬 WeChatPadPro {} HTTP {}", path, resp.code());
                    return null;
                }
                return (ObjectNode) mapper.readTree(resp.body().string());
            }
        } catch (Exception e) {
            log.warn("💬 WeChatPadPro {} 调用异常（降级）: {}", path, e.getMessage());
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
