package com.zh.agent.service;

import com.zh.entity.TokenUsage;
import com.zh.mapper.TokenUsageMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;

/**
 * 模型用量落库。
 *
 * <p>记录走独立 IO 线程池且失败只记日志，是因为统计属于旁路观测，
 * 绝不能因为它写库失败或变慢而影响正在进行的对话。
 */
@Slf4j
@Component
public class TokenUsageRecorder {

    private final TokenUsageMapper mapper;
    private final ExecutorService ioExecutor;

    public TokenUsageRecorder(TokenUsageMapper mapper,
                              @Qualifier("ioExecutor") ExecutorService ioExecutor) {
        this.mapper = mapper;
        this.ioExecutor = ioExecutor;
    }

    public static int usageInt(Map<?, ?> usage, String key) {
        if (usage == null) return 0;
        Object v = usage.get(key);
        // 上游偶尔把 token 数给成字符串；解析失败按 0 处理，统计不该因为一个字段把整条记录丢掉。
        if (v instanceof Number n) return Math.max(0, n.intValue());
        if (v instanceof String s) {
            try { return Math.max(0, Integer.parseInt(s.trim())); } catch (NumberFormatException ignored) { }
        }
        return 0;
    }

    public static int usageDetail(Map<?, ?> usage, String detailsKey, String field) {
        if (usage == null) return 0;
        Object d = usage.get(detailsKey);
        if (!(d instanceof Map<?, ?> map)) return 0;
        return usageInt(map, field);
    }

    public static String preview(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) return "";
        // 从后往前找最后一条 user：工具回填和助手发言都不算「用户说了什么」。
        for (int i = messages.size() - 1; i >= 0; i--) {
            Map<String, Object> m = messages.get(i);
            if (m == null || !"user".equals(m.get("role"))) continue;
            Object c = m.get("content");
            String text;
            if (c instanceof String s) text = s;
            else if (c instanceof List<?> list) {
                StringBuilder sb = new StringBuilder();
                for (Object x : list) {
                    if (!(x instanceof Map<?, ?> part)) continue;
                    Object t = part.get("type");
                    if (sb.length() > 0) sb.append(' ');
                    if ("text".equals(t)) sb.append(String.valueOf(part.get("text") == null ? "" : part.get("text")));
                    else sb.append('[').append(t == null ? "?" : t).append(']');
                }
                text = sb.toString();
            } else text = "";
            text = text.replaceAll("\\s+", " ").trim();
            return text.length() <= 80 ? text : text.substring(0, 80) + "…";
        }
        return "";
    }

    public void record(long userId, String scene, String model, int promptTokens, int completionTokens,
                       int reasoningTokens, int cachedTokens, int totalTokens, int durationMs,
                       String inputPreview, boolean success, String errorMsg) {
        try {
            ioExecutor.execute(() -> {
                try {
                    TokenUsage row = new TokenUsage();
                    row.setUserId(userId);
                    // 列宽是硬上限，超长会直接抛 SQL 异常；宁可截断，也别让整条流水丢掉。
                    row.setScene(scene == null ? "" : scene.length() > 32 ? scene.substring(0, 32) : scene);
                    row.setModel(model == null ? "" : model.length() > 96 ? model.substring(0, 96) : model);
                    row.setPromptTokens(promptTokens);
                    row.setCompletionTokens(completionTokens);
                    row.setReasoningTokens(reasoningTokens);
                    row.setCachedTokens(cachedTokens);
                    row.setTotalTokens(totalTokens);
                    row.setDurationMs(durationMs);
                    row.setInputPreview(inputPreview == null ? "" :
                            inputPreview.length() > 200 ? inputPreview.substring(0, 200) : inputPreview);
                    row.setSuccess(success ? 1 : 0);
                    row.setErrorMessage(errorMsg == null ? "" :
                            errorMsg.length() > 200 ? errorMsg.substring(0, 200) : errorMsg);
                    row.setCreatedAt(LocalDateTime.now());
                    mapper.insert(row);
                } catch (Exception e) {

                    log.debug("token 流水写入跳过: {}", e.getMessage());
                }
            });
        } catch (Exception e) {
            log.debug("token 流水任务提交失败: {}", e.getMessage());
        }
    }
}
