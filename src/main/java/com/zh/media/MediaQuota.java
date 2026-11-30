package com.zh.media;

/**
 * 媒体分享的配额判定。
 *
 * <p>把间隔与次数限制做成纯函数，是为了让配额规则可单测，
 * 也便于在不同入口复用同一套判定。
 */
public final class MediaQuota {

    private MediaQuota() {
    }

    public record Decision(boolean allow, String reason) {
        static Decision ok() {
            return new Decision(true, "");
        }

        static Decision no(String reason) {
            return new Decision(false, reason);
        }
    }

    public static Decision shareAllowed(long nowMs, long lastShareAtMs, int intervalMinutes,
                                        int sharedToday, int dailyLimit) {
        if (dailyLimit <= 0) {
            return Decision.no("分享配额为 0（禁用）");
        }
        if (sharedToday >= dailyLimit) {
            return Decision.no("今日分享配额已用尽（" + sharedToday + "/" + dailyLimit + "）");
        }
        if (lastShareAtMs > 0 && intervalMinutes > 0
                && nowMs - lastShareAtMs < intervalMinutes * 60_000L) {
            return Decision.no("距上次分享不足 " + intervalMinutes + " 分钟");
        }
        return Decision.ok();
    }

    public static Decision commentAllowed(long nowMs, long lastCommentAtMs,
                                          int commentsToday, int dailyLimit) {
        if (dailyLimit <= 0) {
            return Decision.no("评论配额为 0（功能关闭）");
        }
        if (commentsToday >= dailyLimit) {
            return Decision.no("今日评论配额已用尽（" + commentsToday + "/" + dailyLimit + "）");
        }
        if (lastCommentAtMs > 0 && nowMs - lastCommentAtMs < 10 * 60_000L) {
            return Decision.no("距上次评论不足 10 分钟（防连发）");
        }
        return Decision.ok();
    }

    public static boolean isSameDay(String dayA, String dayB) {
        return dayA != null && dayA.equals(dayB);
    }
}
