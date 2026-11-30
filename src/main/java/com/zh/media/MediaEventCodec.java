package com.zh.media;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.List;

/**
 * 媒体 agent（media-agent，抖音/B站"眼睛和手"）事件编解码器（纯函数，无 IO）。
 * <p>
 * agent → QQbot 入站：ping（心跳）/ watch_summary（观后摘要）/ status（运行状态播报）；
 * QQbot → agent 出站：pong。协议为 {@code {"type":...}} JSON，与 /ws/pet 同风格，
 * 后续 P1/P2 扩展 dm_message（私信收到）/ action（回复/分享/评论指令）。
 * <p>
 * 降级死命令：encode / decode 任何异常都由调用方吞掉，绝不影响聊天主流程。
 */
public class MediaEventCodec {

    /** 入站事件类型 */
    public enum EventType { PING, WATCH_SUMMARY, STATUS, DM_MESSAGE, SHARE_DONE, COMMENT_EVENT }

    /** 文本字段统一截断，防止超长刷屏（与 PetEventCodec 同标准） */
    private static final int MAX_TEXT_LENGTH = 300;

    /** 分镜图 base64 上限（约 1.5MB 原始图），超限直接拒绝 */
    private static final int MAX_IMAGE_B64_LENGTH = 2_000_000;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** agent 上报的单条视频观感（P0 纯文本；storyboard 分镜图 P2 起才上） */
    public record MediaVideo(String title, String author, String caption,
                             int durationSec, int watchedSec, boolean liked) {}

    /**
     * 解析后的入站事件。
     * watch_summary 携带 platform/videos/note；status 携带 text；
     * dm_message 携带 platform/senderId/senderName/text/msgId（msgId 供去重）。
     */
    public record MediaEvent(EventType type, String platform, List<MediaVideo> videos,
                             String note, String text,
                             String senderId, String senderName, String msgId) {}

    /** 摘要单次视频条数上限，超出部分直接丢弃（防异常 agent 刷爆 LLM） */
    private static final int MAX_VIDEOS_PER_SUMMARY = 20;

    // ===== 出站 =====

    /** 心跳应答 */
    public static String pong() {
        return "{\"type\":\"pong\"}";
    }

    /** 指令：让 agent 发抖音私信文本（许可名单/去重由 bot 侧把好关，agent 只管执行） */
    public static String dmSend(String toId, String toName, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "dm_send");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("text", clamp(text));
        return node.toString();
    }

    /** 指令：让 agent 把当前/最近观看的视频以卡片分享给指定会话（P1 分享闭环） */
    public static String dmShareVideo(String toId, String toName, String videoId) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "dm_share_video");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("videoId", clamp(videoId));
        return node.toString();
    }

    /** 指令：P3 点单评论阶段1——agent 看一条新视频并上报候选 */
    public static String commentRequest(String toId, String toName) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "comment_request");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        return node.toString();
    }

    /** 指令：P3 点单评论阶段2——发布 bot AI 生成的评论文本 */
    public static String commentSend(String toId, String toName, String text) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("type", "action");
        node.put("action", "comment_send");
        node.put("toId", clamp(toId));
        node.put("toName", clamp(toName));
        node.put("text", clamp(text));
        return node.toString();
    }

    /**
     * 下发额度体系（P2）：观看时段 / 每日观看分钟 / 分享·评论日配额 / 已读拟人化延迟 / 内容闸。
     * bot 在 agent 接入和后台保存配置时推送；agent 热应用，不重启。数值越界在此钳制。
     */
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
        if (readDelayMinSec > readDelayMaxSec) { // 配反了就交换，不废掉功能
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

    // ===== 入站 =====

    /**
     * 解析 media-agent 发来的 JSON。非法 JSON / 未知 type / 字段越限返回 null，由调用方静默丢弃。
     */
    public static MediaEvent decode(String payload) {
        if (payload == null || payload.isBlank()) return null;
        try {
            JsonNode node = MAPPER.readTree(payload);
            String type = node.path("type").asText("");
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
                // 点单分享回执（P1-6）：agent 分享完当前视频后上报标题/作者（videos 单条），
                // note="sent"/"failed"；bot 据此生成幽幽评语+写记忆
                case "share_done" -> {
                    List<MediaVideo> sv = parseVideos(node.path("videos"));
                    if (sv == null || sv.isEmpty()) yield null;
                    yield new MediaEvent(EventType.SHARE_DONE, platform, sv,
                            node.path("note").asText("failed"), null, null, null, null);
                }
                // 点单评论事件（P3）：note="candidate"（候选，text 空）/"done"/"failed"（done 时
                // text=已发布的评论文本）；videos 单条承载标题/作者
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
            if (title == null || title.isBlank()) continue; // 无标题的条目没法讲给主人听，丢弃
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
