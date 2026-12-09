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
 * 回复解析器（阶段四）：
 * 1. 从模型回复中剥离 <!--BOT_META {...} --> 元数据（主人不可见）
 * 2. 容错解析 JSON（兼容各种模型输出变形）
 * 3. 联动落库：记忆 -> MemoryService，好感度/心情 -> StateManager
 *
 * 铁律：解析/落库的任何失败都不允许影响回复本身
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ResponseParser {

    private final ObjectMapper mapper;
    private final MemoryService memoryService;
    private final StateManager stateManager;

    private static final String META_TOKEN = "BOT_META";

    /** 标准格式：<!--BOT_META ... --> */
    private static final Pattern META_COMMENT =
            Pattern.compile("<!--\\s*BOT_META.*?-->", Pattern.DOTALL);
    /** 变形：有开头没结尾（模型忘写 -->） */
    private static final Pattern META_COMMENT_UNCLOSED =
            Pattern.compile("<!--\\s*BOT_META.*", Pattern.DOTALL);
    /** 变形：方括号包裹 [BOT_META {...}] */
    private static final Pattern META_BRACKET =
            Pattern.compile("\\[\\s*BOT_META\\s*\\{.*}\\s*]", Pattern.DOTALL);

    /**
     * 主入口：清洗回复 + 应用元数据副作用（P5：返回 {@link ReplyResult}，把 tts 参数一起带出）
     *
     * @return 文本 + 模型显式语音参数（无则 {@link com.zh.tts.TtsParam#EMPTY}）
     */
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
            log.warn("⚠️ 检测到 BOT_META 但提取失败，仅做文本清洗 userId={}", userId);
        }

        if (clean.isBlank()) {
            log.warn("⚠️ 剥离元数据后正文为空，尝试抢救可见文本 userId={}", userId);
            return new ReplyResult(salvageFallback(rawReply), tts);
        }
        return new ReplyResult(clean, tts);
    }

    /**
     * 提取 BOT_META 中的 JSON（括号配对扫描，兼容字符串内转义引号）
     * @return JSON 串；无元数据或括号不配对返回 null
     */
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
        return null; // 括号不配对，放弃提取（外层走清洗兜底）
    }

    /**
     * 纯清洗：从回复中移除元数据（含各种变形），不动正文
     */
    public String stripMeta(String raw) {
        String s = raw;
        s = META_COMMENT.matcher(s).replaceAll("");
        s = META_BRACKET.matcher(s).replaceAll("");
        s = META_COMMENT_UNCLOSED.matcher(s).replaceAll("");

        // 兜底：仍残留含 BOT_META 的整行（比如模型把格式约定抄了一遍）
        if (s.contains(META_TOKEN)) {
            s = Arrays.stream(s.split("\\r?\\n"))
                    .filter(line -> !line.contains(META_TOKEN))
                    .collect(Collectors.joining("\n"));
        }
        // 清理剥离后残留的孤立分隔符
        return s.replaceAll("^\\|+", "").replaceAll("\\|+$", "").trim();
    }

    /**
     * 解析并应用元数据：记忆落库 + 状态更新（全量 try/catch，绝不影响回复）
     *
     * @return 模型显式语音参数；解析失败或无 tts 字段时返回 {@link com.zh.tts.TtsParam#EMPTY}
     */
    private com.zh.tts.TtsParam applyMeta(long userId, String metaJson) {
        try {
            BotMeta meta = mapper.readValue(metaJson, BotMeta.class);

            // P5：语音参数先取出（纯内存，不涉外部依赖，失败也只丢参数不影响正文）
            com.zh.tts.TtsParam ttsParam = com.zh.tts.TtsParam.fromMeta(meta.getTts());

            // 2026-12-07 supersede：先取本轮「编号 → id」映射再归档。
            // 顺序不能反——saveMemories 会清检索缓存，之后就拿不到编号映射了。
            // 先归档后写入：旧记忆已被推翻，新记忆紧接着补上，避免两条并存的窗口期。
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
                // extreme 非空走 R3 极端通道，忽略本次 affection（PLAN §1.6 互斥）
                if (sd.getExtreme() != null && !sd.getExtreme().isBlank()) {
                    stateManager.updateStateFromMeta(userId, Map.of("extreme", sd.getExtreme()));
                } else if (sd.getAffection() != null) {
                    // 日常通道：保持 ±5（正好符合 R1），RedisStateManager 内 AffectionPolicy 还会按 R2/R4 结算
                    stateManager.updateStateFromMeta(userId, Map.of("affection", clampDelta(sd.getAffection())));
                }
                if (sd.getMoodToday() != null && !sd.getMoodToday().isBlank()) {
                    stateManager.updateMood(userId, sd.getMoodToday());
                }
            }
            log.info("🧩 BOT_META 已应用 userId={} 新记忆 {} 条 作废 {} 条 tts={}", userId, saved, archived, ttsParam);

            return ttsParam;
        } catch (Exception e) {
            log.warn("⚠️ BOT_META 解析/应用失败（不影响回复）: {} | 原文: {}",
                    e.getMessage(), abbreviate(metaJson));
            return com.zh.tts.TtsParam.EMPTY;
        }
    }

    /** 好感度防御性夹取（RedisStateManager 的 Lua 内还有二次夹取，双保险） */
    private int clampDelta(int delta) {
        return Math.max(-5, Math.min(5, delta));
    }

    /** 元数据剥离后正文为空时的抢救：找第一行"不像元数据"的文本 */
    private String salvageFallback(String raw) {
        for (String line : raw.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            if (t.contains(META_TOKEN) || t.contains("{") || t.contains("<!--") || t.contains("-->")) {
                continue;
            }
            return t;
        }
        return ""; // 真的没有正文：调用方会用默认短回复兜底
    }

    private String abbreviate(String s) {
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }
}
