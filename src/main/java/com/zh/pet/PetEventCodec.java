package com.zh.pet;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * 桌宠协议的编解码。
 *
 * <p>命令类型集中枚举并做长度校验，是为了让客户端与服务端的协议演进
 * 有单一事实来源，减少字段对不齐的问题。
 */
public class PetEventCodec {

    public enum CommandType { POKE, PING, GET_STATE, CALL_START, CALL_TEXT, CALL_END, SCREEN, TOUCH, GET_MEMORIES }

    public static final java.util.Set<String> TOUCH_ACTIONS =
            java.util.Set.of("head_pat", "tickle", "leg_poke");

    public record PetCommand(CommandType type, String text, String image, boolean force) {}

    private static final int MAX_TEXT_LENGTH = 300;

    private static final int MAX_IMAGE_B64_LENGTH = 2_000_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public static String message(long userId, String nickname, boolean isGroup, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "message");
        node.put("userId", userId);
        node.put("nickname", clamp(nickname));
        node.put("isGroup", isGroup);
        node.put("text", clamp(text));
        return node.toString();
    }

    public static String reply(long userId, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "reply");
        node.put("userId", userId);
        node.put("text", clamp(text));
        return node.toString();
    }

    public static String proactive(long userId, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "proactive");
        node.put("userId", userId);
        node.put("text", clamp(text));
        return node.toString();
    }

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

    public static String pong() {
        return "{\"type\":\"pong\"}";
    }

    public static String callReply(String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "call_reply");
        node.put("text", clamp(text));
        return node.toString();
    }

    public static String callVoice(String path, String emotion) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "call_voice");
        node.put("path", clamp(path));
        node.put("emotion", clamp(emotion));
        return node.toString();
    }

    public static String screenWatch(boolean enabled, int intervalMinutes) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "screen_watch");
        node.put("enabled", enabled);
        node.put("interval", Math.max(1, intervalMinutes));
        return node.toString();
    }

    public static String memories(java.util.List<String> contents) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "memories");
        var arr = node.putArray("items");
        for (String c : contents) {
            arr.add(clamp(c));
        }
        return node.toString();
    }

    public static String mediaWatch(String platform, int count, String title) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "media_watch");
        node.put("platform", clamp(platform));
        node.put("count", Math.max(0, count));
        node.put("title", clamp(title));
        return node.toString();
    }

    public static String blogEvent(String kind, String title) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "blog_event");
        node.put("kind", clamp(kind));
        node.put("title", clamp(title));
        return node.toString();
    }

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
