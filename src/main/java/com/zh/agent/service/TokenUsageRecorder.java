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
 * LLM 调用 token 流水记录器（2026-12-07）。
 * <p>
 * 写入异步（复用 ioExecutor），token 统计绝不能阻塞聊天主链；表缺失/DB 异常静默吞掉——
 * 这是可观测性增益项，不是硬依赖（与 RAG 熔断同原则）。
 */
@Slf4j
@Component
public class TokenUsageRecorder {

    private final TokenUsageMapper mapper;
    private final ExecutorService ioExecutor;

    // 显式构造器：@Qualifier 必须标在参数上（Lombok @RequiredArgsConstructor 不复制字段注解，
    // 且 MediaExecutorConfig 有 mediaExecutor/ioExecutor 两个 ExecutorService bean）
    public TokenUsageRecorder(TokenUsageMapper mapper,
                              @Qualifier("ioExecutor") ExecutorService ioExecutor) {
        this.mapper = mapper;
        this.ioExecutor = ioExecutor;
    }

    /** 从 API 响应 usage 里安全取整数（中转可能缺字段） */
    public static int usageInt(Map<?, ?> usage, String key) {
        if (usage == null) return 0;
        Object v = usage.get(key);
        if (v instanceof Number n) return Math.max(0, n.intValue());
        if (v instanceof String s) {
            try { return Math.max(0, Integer.parseInt(s.trim())); } catch (NumberFormatException ignored) { }
        }
        return 0;
    }

    /**
     * 从 usage 的嵌套 details 里取整数。
     * 实测中转返回：completion_tokens_details.reasoning_tokens / prompt_tokens_details.cached_tokens。
     * 缺字段返回 0（老版本中转没有 details 时不应炸）。
     */
    public static int usageDetail(Map<?, ?> usage, String detailsKey, String field) {
        if (usage == null) return 0;
        Object d = usage.get(detailsKey);
        if (!(d instanceof Map<?, ?> map)) return 0;
        return usageInt(map, field);
    }

    /**
     * 从 messages 里取最后一条 user 内容摘要（最多 80 字），多模态 content（List）记为 [图片] 等占位。
     * 只取原文前 80 字——不调用 sanitize，摘要用于后台排查，不能因此引入额外处理。
     */
    public static String preview(List<Map<String, Object>> messages) {
        if (messages == null || messages.isEmpty()) return "";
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

    /**
     * 异步写一行。任何异常都吞掉（可观测性不是硬依赖）。
     */
    public void record(long userId, String scene, String model, int promptTokens, int completionTokens,
                       int reasoningTokens, int cachedTokens, int totalTokens, int durationMs,
                       String inputPreview, boolean success, String errorMsg) {
        try {
            ioExecutor.execute(() -> {
                try {
                    TokenUsage row = new TokenUsage();
                    row.setUserId(userId);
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
                    // 表还没建 / DB 抖动：静默跳过，不要刷屏
                    log.debug("token 流水写入跳过: {}", e.getMessage());
                }
            });
        } catch (Exception e) {
            log.debug("token 流水任务提交失败: {}", e.getMessage());
        }
    }
}
