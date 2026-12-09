package com.zh.service;

import java.util.ArrayList;
import java.util.List;

/**
 * 内容投递目标的解析。
 *
 * <p>把目标配置的容错逻辑集中在这里，避免各调用点各写一套解析，
 * 导致同一份配置在不同功能里行为不一致。
 */
public final class FeedTargets {

    private FeedTargets() {
    }

    public record FeedTarget(String type, long id) {
    }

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