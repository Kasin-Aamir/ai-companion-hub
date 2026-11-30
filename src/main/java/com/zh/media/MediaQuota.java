package com.zh.media;

/**
 * 媒体额度判定（P2，纯函数无 IO，配单测）。
 * <p>
 * 闸门判定只依赖传入参数：调用方（MediaWatchService）负责持有状态
 * （上次分享时间戳 / 当日已分享次数 / 当日日期键），本类只回答"现在能不能分享"。
 * 观看时段/分钟配额的判定在 agent 侧（bot 只经 WS 下发限额）。
 */
public final class MediaQuota {

    private MediaQuota() {
    }

    /** 判定结果：allow=false 时 reason 给人看的拒绝原因（进日志） */
    public record Decision(boolean allow, String reason) {
        static Decision ok() {
            return new Decision(true, "");
        }

        static Decision no(String reason) {
            return new Decision(false, reason);
        }
    }

    /**
     * 主动分享闸门：日配额 + 最小间隔。
     *
     * @param nowMs           当前时间戳（毫秒）
     * @param lastShareAtMs   上次分享时间戳；0=本次会话从未分享过（间隔闸不拦首次）
     * @param intervalMinutes 两次分享最小间隔（分钟）；&lt;=0 视为不设间隔
     * @param sharedToday     今日已分享次数（调用方负责跨天清零）
     * @param dailyLimit      每日分享配额；&lt;=0 = 禁用分享
     */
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

    /**
     * 评论闸门（P3）：日配额 + 固定最小间隔（10 分钟，防连发触发风控——评论是公开行为，
     * 比分享更敏感；间隔暂不进配置，够用再提键）。
     *
     * @param commentsToday 今日已评论次数（调用方负责跨天清零）
     * @param dailyLimit    每日评论配额；&lt;=0 = 禁用评论（mediaCommentDailyLimit 默认 0=关死）
     */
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

    /** 跨天判定：日期键（yyyy-MM-dd）不一致 = 新的一天，配额应清零 */
    public static boolean isSameDay(String dayA, String dayB) {
        return dayA != null && dayA.equals(dayB);
    }
}
