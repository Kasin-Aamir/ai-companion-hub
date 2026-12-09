package com.zh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zh.entity.TokenUsage;
import com.zh.mapper.TokenUsageMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Token 消耗后台接口（/api/admin/token/**，复用 X-Admin-Key 鉴权）。
 * 数据源 bot_token_usage（AIService.callApi 每次调用异步落库）。
 * 表未建/库没连时不炸：返回 success=false + 可读 msg（与 ChatLogAdminController 同策略）。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/token")
public class TokenUsageAdminController {

    private final TokenUsageMapper mapper;

    public TokenUsageAdminController(TokenUsageMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 汇总 + 趋势 + 场景/模型分布 + 明细。
     * userId <= 0 看全局；days 1~90；明细最多 500 条。
     */
    @GetMapping("/usage")
    public Map<String, Object> usage(@RequestParam(value = "userId", defaultValue = "0") long userId,
                                     @RequestParam(value = "days", defaultValue = "7") int days,
                                     @RequestParam(value = "limit", defaultValue = "200") int limit) {
        Map<String, Object> resp = new HashMap<>();
        try {
            int d = Math.max(1, Math.min(90, days));
            int cap = Math.max(10, Math.min(500, limit));
            LocalDateTime since = LocalDate.now().minusDays(d - 1L).atStartOfDay();

            Map<String, Object> data = new HashMap<>();
            data.put("days", d);
            data.put("since", since.toString());
            data.put("summary", mapper.summary(userId, since));
            data.put("daily", mapper.daily(userId, since));
            data.put("scenes", mapper.byScene(userId, since));
            data.put("models", mapper.byModel(userId, since));

            LambdaQueryWrapper<TokenUsage> qw = new LambdaQueryWrapper<TokenUsage>()
                    .ge(TokenUsage::getCreatedAt, since)
                    .orderByDesc(TokenUsage::getId)
                    .last("LIMIT " + cap);
            if (userId > 0) qw.eq(TokenUsage::getUserId, userId);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (TokenUsage t : mapper.selectList(qw)) {
                Map<String, Object> r = new HashMap<>();
                r.put("id", t.getId());
                r.put("userId", t.getUserId());
                r.put("scene", t.getScene());
                r.put("model", t.getModel());
                r.put("promptTokens", t.getPromptTokens());
                r.put("completionTokens", t.getCompletionTokens());
                r.put("reasoningTokens", t.getReasoningTokens());
                r.put("cachedTokens", t.getCachedTokens());
                r.put("totalTokens", t.getTotalTokens());
                r.put("durationMs", t.getDurationMs());
                r.put("inputPreview", t.getInputPreview());
                r.put("success", t.getSuccess());
                r.put("errorMessage", t.getErrorMessage());
                r.put("createTime", t.getCreatedAt() == null ? null : t.getCreatedAt().toString());
                rows.add(r);
            }
            data.put("rows", rows);

            resp.put("success", true);
            resp.put("data", data);
        } catch (Exception e) {
            log.warn("token 消耗查询失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "查询失败（表还没建？执行 sql/p13_token_usage.sql）");
        }
        return resp;
    }
}
