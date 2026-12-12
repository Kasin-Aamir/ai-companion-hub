package com.zh.agent.component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zh.entity.BotMeta;
import com.zh.agent.service.MemoryService;
import com.zh.state.StateManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 模型输出的结构化解析器。
 *
 * <p>负责剥离 BOT_META 注释块、还原正文与语音参数。元数据只认成对注释，
 * 遇到未闭合的情况按截断处理，防止模型少写一个结尾就把整段回复吞掉。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResponseParser {

    private final ObjectMapper mapper;
    private final MemoryService memoryService;
    private final StateManager stateManager;

    private static final String META_TOKEN = "BOT_META";

    private static final Pattern META_COMMENT =
            Pattern.compile("<!--\\s*BOT_META.*?-->", Pattern.DOTALL);

    private static final Pattern META_COMMENT_UNCLOSED =
            Pattern.compile("<!--\\s*BOT_META.*", Pattern.DOTALL);

    private static final Pattern META_BRACKET =
            Pattern.compile("\\[\\s*BOT_META\\s*\\{.*}\\s*]", Pattern.DOTALL);

    public ReplyResult processReply(long userId, String rawReply) {
        if (rawReply == null || rawReply.isBlank()) {
            return ReplyResult.EMPTY;
        }
        String metaJson = extractMetaJson(rawReply);
        String clean = stripMeta(rawReply);

        com.zh.tts.TtsParam tts = com.zh.tts.TtsParam.EMPTY;
        if (metaJson != null) {
            tts = applyMeta(userId, metaJson);
        } else if (rawReply.contains(META_TOKEN)) {
            log.warn("检测到 BOT_META 但提取失败，仅做文本清洗 userId={}", userId);
        }

        if (clean.isBlank()) {
            // 整段都被元数据占满时，从原文里捞一行能看的：宁可回一句残的，也别回空气。
            log.warn("剥离元数据后正文为空，尝试抢救可见文本 userId={}", userId);
            return new ReplyResult(salvageFallback(rawReply), tts);
        }
        return new ReplyResult(clean, tts);
    }

    public String extractMetaJson(String raw) {
        int token = raw.indexOf(META_TOKEN);
        if (token < 0) {
            return null;
        }
        int braceStart = raw.indexOf('{', token);
        if (braceStart < 0) {
            return null;
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        // 逐字符找配对的右花括号，并跳过字符串内的括号与转义：
        // 正文里出现「{」时按第一个右括号截断会把 JSON 截成半截。
        for (int i = braceStart; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (escaped) { escaped = false; continue; }
            if (c == '\\' && inString) { escaped = true; continue; }
            if (c == '"') { inString = !inString; continue; }
            if (inString) { continue; }
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return raw.substring(braceStart, i + 1);
                }
            }
        }
        return null;
    }

    public String stripMeta(String raw) {
        String s = raw;
        // 先删成对的，再删未闭合的：顺序反了，未闭合规则会把后面正常正文一起吃掉。
        s = META_COMMENT.matcher(s).replaceAll("");
        s = META_BRACKET.matcher(s).replaceAll("");
        s = META_COMMENT_UNCLOSED.matcher(s).replaceAll("");

        if (s.contains(META_TOKEN)) {
            s = Arrays.stream(s.split("\\r?\\n"))
                    .filter(line -> !line.contains(META_TOKEN))
                    .collect(Collectors.joining("\n"));
        }

        return s.replaceAll("^\\|+", "").replaceAll("\\|+$", "").trim();
    }

    private com.zh.tts.TtsParam applyMeta(long userId, String metaJson) {
        try {
            BotMeta meta = mapper.readValue(metaJson, BotMeta.class);

            com.zh.tts.TtsParam ttsParam = com.zh.tts.TtsParam.fromMeta(meta.getTts());

            int archived = 0;
            if (meta.getSupersede() != null && !meta.getSupersede().isEmpty()) {
                archived = memoryService.archiveByOrdinals(
                        userId, meta.getSupersede(), memoryService.recentMemoryIds(userId));
            }

            int saved = 0;
            if (meta.getRemember() != null && !meta.getRemember().isEmpty()) {
                saved = memoryService.saveMemories(userId, meta.getRemember());
            }

            BotMeta.StateDelta sd = meta.getStateDelta();
            if (sd != null) {

                if (sd.getExtreme() != null && !sd.getExtreme().isBlank()) {
                    // 极端情绪优先于普通加减：一次暴击不该再叠加当日普通额度。
                    stateManager.updateStateFromMeta(userId, Map.of("extreme", sd.getExtreme()));
                } else if (sd.getAffection() != null) {
                    // 模型给的增量夹在 ±5：单条消息不该决定关系走向。
                    stateManager.updateStateFromMeta(userId, Map.of("affection", clampDelta(sd.getAffection())));
                }
                if (sd.getMoodToday() != null && !sd.getMoodToday().isBlank()) {
                    stateManager.updateMood(userId, sd.getMoodToday());
                }
            }
            log.info("BOT_META 已应用 userId={} 新记忆 {} 条 作废 {} 条 tts={}", userId, saved, archived, ttsParam);

            return ttsParam;
        } catch (Exception e) {
            log.warn("BOT_META 解析/应用失败（不影响回复）: {} | 原文: {}",
                    e.getMessage(), abbreviate(metaJson));
            return com.zh.tts.TtsParam.EMPTY;
        }
    }

    private int clampDelta(int delta) {
        return Math.max(-5, Math.min(5, delta));
    }

    private String salvageFallback(String raw) {
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.contains(META_TOKEN) || t.contains("{") || t.contains("<!--") || t.contains("-->")) {
                continue;
            }
            return t;
        }
        return "";
    }

    private String abbreviate(String s) {
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
