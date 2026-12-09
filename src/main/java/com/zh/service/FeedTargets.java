package com.zh.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 推送目标解析（"group:群号,friend:QQ号"），问候等定时任务共用。
 */
public final class FeedTargets {

    private FeedTargets() {
    }

    /** 一个推送目标：type = group | friend，id = 群号 / QQ 号 */
    public record FeedTarget(String type, long id) {
    }

    /**
     * 解析目标串。分隔符支持中英文逗号、分号、空白；type 只认 group/friend，id 必须为正数。
     */
    public static List<FeedTarget> parse(String raw) {
        List<FeedTarget> out = new ArrayList<>();
        if (raw == null || raw.isBlank()) return out;
        for (String piece : raw.trim().split("[,，;；\\s]+")) {
            if (piece.isBlank()) continue;
            String[] kv = piece.trim().split("[:：]", 2);
            if (kv.length != 2) continue;
            String type = kv[0].trim().toLowerCase();
            long id;
            try {
                id = Long.parseLong(kv[1].trim());
            } catch (NumberFormatException e) {
                continue;
            }
            if (id <= 0) continue;
            if ("group".equals(type) || "friend".equals(type)) out.add(new FeedTarget(type, id));
        }
        return out;
    }
}