package com.zh.pet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 桌宠事件编解码器（纯函数，无 IO）。
 * <p>
 * QQbot → Pet 出站事件：message / reply / proactive / state / pong；
 * Pet → QQbot 入站命令：poke（= 主人戳幽幽）/ ping。
 * 协议为 {@code {"type":...}} JSON，预留 {@code call} 等后续事件类型扩展位（本期不实现）。
 * <p>
 * 降级死命令：encode / decode 任何异常都由调用方吞掉，绝不影响聊天主流程。
 */
public class PetEventCodec {

    /** 入站命令类型 */
    public enum CommandType { POKE, PING, GET_STATE, CALL_START, CALL_TEXT, CALL_END, SCREEN, TOUCH, GET_MEMORIES }

    /** 摸头互动动作白名单（分区触摸：头/身体/腿） */
    public static final java.util.Set<String> TOUCH_ACTIONS =
            java.util.Set.of("head_pat", "tickle", "leg_poke");

    /**
     * 解析后的入站命令。
     * call_text 携带 text；screen 携带 image（base64 JPEG）与 force（手动触发可越过最小间隔）。
     */
    public record PetCommand(CommandType type, String text, String image, boolean force) {}

    /** 出站文本字段统一截断，防止超长刷屏/大帧 */
    private static final int MAX_TEXT_LENGTH = 300;

    /** screen 命令 base64 上限（约 1.5MB 原始图），超限直接拒绝 */
    private static final int MAX_IMAGE_B64_LENGTH = 2_000_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // ===== 出站事件 =====

    /** 收到消息事件：桌宠播"注意到"动画 */
    public static String message(long userId, String nickname, boolean isGroup, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "message");
        node.put("userId", userId);
        node.put("nickname", clamp(nickname));
        node.put("isGroup", isGroup);
        node.put("text", clamp(text));
        return node.toString();
    }

    /** bot 回复发出事件：桌宠播说话动画 + 气泡 */
    public static String reply(long userId, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "reply");
        node.put("userId", userId);
        node.put("text", clamp(text));
        return node.toString();
    }

    /** 主动消息发出事件：桌宠弹提醒 */
    public static String proactive(long userId, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "proactive");
        node.put("userId", userId);
        node.put("text", clamp(text));
        return node.toString();
    }

    /** 状态同步事件：好感度数值 + 等级词 + 今日心情 + 相识天数（桌宠"查看状态"面板与状态栏共用） */
    public static String state(long userId, int affection, String levelWord, String mood, int daysKnown) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "state");
        node.put("userId", userId);
        node.put("affection", affection);
        node.put("level", Math.min(10, Math.max(0, affection) / 1000));
        node.put("levelWord", clamp(levelWord));
        node.put("mood", clamp(mood));
        node.put("daysKnown", Math.max(1, daysKnown));
        return node.toString();
    }

    /** 心跳应答 */
    public static String pong() {
        return "{\"type\":\"pong\"}";
    }

    // ===== 打电话（PLAN §11.6：文字输入 + 语音回复，与聊天共用历史）=====

    /** 通话回复文本（清洗后全文，桌宠追加到通话记录） */
    public static String callReply(String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "call_reply");
        node.put("text", clamp(text));
        return node.toString();
    }

    /** 通话语音：bot 与桌宠同机部署，直接传 TTS 落盘文件绝对路径；emotion 供桌宠表情联动 */
    public static String callVoice(String path, String emotion) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "call_voice");
        node.put("path", clamp(path));
        node.put("emotion", clamp(emotion));
        return node.toString();
    }

    /** 屏幕偷看配置下发：桌宠据此启停自动截屏定时器（关了也下发，让桌宠停表） */
    public static String screenWatch(boolean enabled, int intervalMinutes) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "screen_watch");
        node.put("enabled", enabled);
        node.put("interval", Math.max(1, intervalMinutes));
        return node.toString();
    }

    /** 记忆下发（桌宠"查看状态"面板可视化）：最近仍被召回的前若干条 */
    public static String memories(java.util.List<String> contents) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "memories");
        var arr = node.putArray("items");
        for (String c : contents) {
            arr.add(clamp(c));
        }
        return node.toString();
    }

    /** 幽幽观看动态（PLAN §11 P4 桌宠联动）：media-agent 每批观看摘要到达时推给桌宠做"一起看"反应 */
    public static String mediaWatch(String platform, int count, String title) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "media_watch");
        node.put("platform", clamp(platform));
        node.put("count", Math.max(0, count));
        node.put("title", clamp(title));
        return node.toString();
    }

    /**
     * 博客联动事件（B8 桌宠联动，2026-11-07）：博客有新动态（新文章 post / 新愿望 wish）时
     * 推给桌宠弹气泡。kind=post|wish；title=文章标题或愿望内容（截断在 clamp）。
     */
    public static String blogEvent(String kind, String title) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "blog_event");
        node.put("kind", clamp(kind));
        node.put("title", clamp(title));
        return node.toString();
    }

    // ===== 入站命令 =====

    /**
     * 解析桌宠发来的 JSON。非法 JSON / 未知 type / 空载荷返回 null，由调用方静默丢弃。
     */
    public static PetCommand decode(String payload) {
        if (payload == null || payload.isBlank()) return null;
        try {
            ObjectNode node = (ObjectNode) MAPPER.readTree(payload);
            String type = node.path("type").asText("");
            String text = node.path("text").asText(null);
            String image = node.path("image").asText(null);
            boolean force = node.path("force").asBoolean(false);
            if (image != null && image.length() > MAX_IMAGE_B64_LENGTH) return null;
            return switch (type) {
                case "poke" -> new PetCommand(CommandType.POKE, null, null, false);
                case "ping" -> new PetCommand(CommandType.PING, null, null, false);
                case "get_state" -> new PetCommand(CommandType.GET_STATE, null, null, false);
                case "call_start" -> new PetCommand(CommandType.CALL_START, null, null, false);
                case "call_text" -> text == null || text.isBlank() ? null
                        : new PetCommand(CommandType.CALL_TEXT, text.trim(), null, false);
                case "call_end" -> new PetCommand(CommandType.CALL_END, null, null, false);
                case "screen" -> image == null || image.isBlank() ? null
                        : new PetCommand(CommandType.SCREEN, null, image, force);
                case "touch" -> text == null || !TOUCH_ACTIONS.contains(text) ? null
                        : new PetCommand(CommandType.TOUCH, text, null, false);
                case "get_memories" -> new PetCommand(CommandType.GET_MEMORIES, null, null, false);
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    private static String clamp(String s) {
        if (s == null) return "";
        return s.length() <= MAX_TEXT_LENGTH ? s : s.substring(0, MAX_TEXT_LENGTH);
    }
}
