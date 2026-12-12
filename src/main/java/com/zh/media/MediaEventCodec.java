package com.zh.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒体事件与消息的编解码。
 *
 * <p>入站字段统一做长度截断与类型校验，是因为协议端可能传来超大或畸形载荷，
 * 在解析层就挡住，避免污染后续业务逻辑。
 */
public class MediaEventCodec {

    public enum EventType { PING, WATCH_SUMMARY, STATUS, DM_MESSAGE, SHARE_DONE, COMMENT_EVENT }

    private static final int MAX_TEXT_LENGTH = 300;

    private static final int MAX_IMAGE_B64_LENGTH = 2_000_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    public record MediaVideo(String title, String author, String caption,
                             int durationSec, int watchedSec, boolean liked) {}

    public record MediaEvent(EventType type, String platform, List<MediaVideo> videos,
                             String note, String text,
                             String senderId, String senderName, String msgId) {}

    private static final int MAX_VIDEOS_PER_SUMMARY = 20;

    public static String pong() {
        return "{\"type\":\"pong\"}";
    }

    public static String dmSend(String toId, String toName, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "dm_send");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("text", clamp(text));
        return node.toString();
    }

    public static String dmShareVideo(String toId, String toName, String videoId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "dm_share_video");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("videoId", clamp(videoId));
        return node.toString();
    }

    public static String commentRequest(String toId, String toName) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "comment_request");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        return node.toString();
    }

    public static String commentSend(String toId, String toName, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "comment_send");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("text", clamp(text));
        return node.toString();
    }

    public static String limits(int feedStartHour, int feedEndHour, int watchDailyMinutes,
                                int watchDailyCount,
                                int shareDailyLimit, int commentDailyLimit,
                                int shareIntervalMinutes, int readDelayMinSec, int readDelayMaxSec,
                                String skipKeywords, int watchMinDurationSec) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "limits");
        ObjectNode l = node.putObject("limits");
        l.put("feedStartHour", Math.max(0, Math.min(23, feedStartHour)));
        l.put("feedEndHour", Math.max(0, Math.min(23, feedEndHour)));
        l.put("watchDailyMinutes", Math.max(0, Math.min(24 * 60, watchDailyMinutes)));
        l.put("watchDailyCount", Math.max(0, Math.min(9999, watchDailyCount)));
        l.put("shareDailyLimit", Math.max(0, Math.min(999, shareDailyLimit)));
        l.put("commentDailyLimit", Math.max(0, Math.min(999, commentDailyLimit)));
        l.put("shareIntervalMinutes", Math.max(0, Math.min(24 * 60, shareIntervalMinutes)));
        if (readDelayMinSec > readDelayMaxSec) {
            int t = readDelayMinSec;
            readDelayMinSec = readDelayMaxSec;
            readDelayMaxSec = t;
        }
        l.put("readDelayMinSec", Math.max(0, Math.min(600, readDelayMinSec)));
        l.put("readDelayMaxSec", Math.max(0, Math.min(600, readDelayMaxSec)));
        l.put("skipKeywords", clamp(skipKeywords));
        l.put("watchMinDurationSec", Math.max(0, Math.min(120, watchMinDurationSec)));
        return node.toString();
    }

    public static MediaEvent decode(String payload) {
        if (payload == null || payload.isBlank()) return null;
        try {
            JsonNode node = MAPPER.readTree(payload);
            String type = node.path("type").asText("");
            // 关键字段缺失就整条丢弃（返回 null），而不是带着半截数据往下走：
            // 下游要按平台/发送者判断是否处理，缺了只能误判。
            String platform = clamp(node.path("platform").asText(null));
            String note = clamp(node.path("note").asText(null));
            String text = clamp(node.path("text").asText(null));
            String senderId = clamp(node.path("senderId").asText(null));
            String senderName = clamp(node.path("senderName").asText(null));
            String msgId = clamp(node.path("msgId").asText(null));
            return switch (type) {
                case "ping" -> new MediaEvent(EventType.PING, platform, null, note, text, null, null, null);
                case "status" -> text == null || text.isBlank() ? null
                        : new MediaEvent(EventType.STATUS, platform, null, note, text, null, null, null);
                case "watch_summary" -> {
                    List<MediaVideo> videos = parseVideos(node.path("videos"));
                    if (videos == null || videos.isEmpty()) yield null;
                    yield new MediaEvent(EventType.WATCH_SUMMARY, platform, videos, note, null, null, null, null);
                }
                case "dm_message" -> senderId == null || senderId.isBlank()
                        || text == null || text.isBlank() ? null
                        : new MediaEvent(EventType.DM_MESSAGE, platform, null, null, text,
                        senderId, senderName, msgId);

                case "share_done" -> {
                    List<MediaVideo> sv = parseVideos(node.path("videos"));
                    if (sv == null || sv.isEmpty()) yield null;
                    yield new MediaEvent(EventType.SHARE_DONE, platform, sv,
                            node.path("note").asText("failed"), null, null, null, null);
                }

                case "comment_event" -> {
                    List<MediaVideo> cv = parseVideos(node.path("videos"));
                    if (cv == null || cv.isEmpty()) yield null;
                    yield new MediaEvent(EventType.COMMENT_EVENT, platform, cv,
                            node.path("note").asText(""), text, null, null, null);
                }
                default -> null;
            };
        } catch (Exception e) {
            return null;
        }
    }

    private static List<MediaVideo> parseVideos(JsonNode arr) {
        if (!arr.isArray()) return null;
        List<MediaVideo> videos = new ArrayList<>();
        for (JsonNode v : arr) {
            if (videos.size() >= MAX_VIDEOS_PER_SUMMARY) break;
            String title = clamp(v.path("title").asText(null));
            if (title == null || title.isBlank()) continue;
            videos.add(new MediaVideo(
                    title,
                    clamp(v.path("author").asText("")),
                    clamp(v.path("caption").asText("")),
                    Math.max(0, v.path("durationSec").asInt(0)),
                    Math.max(0, v.path("watchedSec").asInt(0)),
                    v.path("liked").asBoolean(false)));
        }
        return videos;
    }

    private static String clamp(String s) {
        if (s == null) return "";
        return s.length() <= MAX_TEXT_LENGTH ? s : s.substring(0, MAX_TEXT_LENGTH);
    }
}
