package com.zh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zh.entity.BotAchievement;
import com.zh.entity.BotMemory;
import com.zh.entity.BotStateLog;
import com.zh.entity.ChatLog;
import com.zh.mapper.BotAchievementMapper;
import com.zh.mapper.BotMemoryMapper;
import com.zh.mapper.BotStateLogMapper;
import com.zh.mapper.ChatLogMapper;
import com.zh.service.ImageGalleryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 聊天记录查看器 + 仪表盘 WebUI 后台 API（admin.html「总览」两页）。
 * 归属 /api/admin/** 复用 AdminAuthInterceptor 的 X-Admin-Key 鉴权。
 * 数据源 chat_log（AIService 落库）+ bot_memory / bot_state_log / bot_achievement 统计。
 * 表未建/库没连时不炸：捕获后返回 success=false + 可读 msg（与 MemoryAdminController 同策略）。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class ChatLogAdminController {

    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private final ChatLogMapper chatLogMapper;
    private final BotMemoryMapper memoryMapper;
    private final BotStateLogMapper stateLogMapper;
    private final BotAchievementMapper achievementMapper;
    private final ImageGalleryService galleryService;

    public ChatLogAdminController(ChatLogMapper chatLogMapper, BotMemoryMapper memoryMapper,
                                  BotStateLogMapper stateLogMapper, BotAchievementMapper achievementMapper,
                                  ImageGalleryService galleryService) {
        this.chatLogMapper = chatLogMapper;
        this.memoryMapper = memoryMapper;
        this.stateLogMapper = stateLogMapper;
        this.achievementMapper = achievementMapper;
        this.galleryService = galleryService;
    }

    /**
     * 聊天记录查询（三种模式，互斥优先级 date > keyword > 最近）：
     * date=yyyy-MM-dd → 当天全量（正序，按气泡时间线渲染）；
     * keyword → 全库内容模糊搜索（倒序，最多 limit 条）；
     * 都不传 → 最近 limit 条（倒序，前端翻页用 beforeId 续拉）。
     */
    @GetMapping("/chatlog/list")
    public Map<String, Object> listChat(@RequestParam("userId") long userId,
                                        @RequestParam(value = "date", required = false) String date,
                                        @RequestParam(value = "keyword", required = false) String keyword,
                                        @RequestParam(value = "limit", defaultValue = "200") int limit) {
        Map<String, Object> resp = new HashMap<>();
        try {
            int cap = Math.max(10, Math.min(500, limit));
            LambdaQueryWrapper<ChatLog> qw = new LambdaQueryWrapper<ChatLog>()
                    .eq(ChatLog::getUserId, userId);
            String mode;
            if (date != null && !date.isBlank()) {
                LocalDate day;
                try {
                    day = LocalDate.parse(date.trim(), DATE_FMT);
                } catch (DateTimeParseException e) {
                    resp.put("success", false);
                    resp.put("msg", "日期格式不对，要 yyyy-MM-dd");
                    return resp;
                }
                qw.ge(ChatLog::getCreateTime, day.atStartOfDay())
                  .lt(ChatLog::getCreateTime, day.plusDays(1).atStartOfDay())
                  .orderByAsc(ChatLog::getCreateTime)
                  .last("LIMIT " + cap);
                mode = "date";
            } else if (keyword != null && !keyword.isBlank()) {
                qw.like(ChatLog::getContent, keyword.trim())
                  .orderByDesc(ChatLog::getCreateTime)
                  .last("LIMIT " + cap);
                mode = "keyword";
            } else {
                qw.orderByDesc(ChatLog::getCreateTime)
                  .last("LIMIT " + cap);
                mode = "recent";
            }
            List<Map<String, Object>> rows = new ArrayList<>();
            for (ChatLog c : chatLogMapper.selectList(qw)) {
                Map<String, Object> r = new HashMap<>();
                r.put("id", c.getId());
                r.put("role", c.getRole());
                r.put("content", c.getContent());
                r.put("createTime", c.getCreateTime() == null ? null : c.getCreateTime().toString());
                rows.add(r);
            }
            resp.put("success", true);
            resp.put("mode", mode);
            resp.put("rows", rows);
        } catch (Exception e) {
            log.warn("聊天记录查询失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "查询失败（数据库没连上？）");
        }
        return resp;
    }

    /** 仪表盘总览：消息统计 + 近 14 天趋势 + 活跃时段 + 记忆/成就/画廊计数 + 当前好感度 */
    @GetMapping("/dashboard/summary")
    public Map<String, Object> dashboard(@RequestParam("userId") long userId) {
        Map<String, Object> resp = new HashMap<>();
        try {
            Map<String, Object> data = new HashMap<>();
            long total = chatLogMapper.selectCount(new LambdaQueryWrapper<ChatLog>()
                    .eq(ChatLog::getUserId, userId));
            LocalDateTime dayStart = LocalDate.now().atStartOfDay();
            long today = chatLogMapper.selectCount(new LambdaQueryWrapper<ChatLog>()
                    .eq(ChatLog::getUserId, userId)
                    .ge(ChatLog::getCreateTime, dayStart));
            long todayUser = chatLogMapper.selectCount(new LambdaQueryWrapper<ChatLog>()
                    .eq(ChatLog::getUserId, userId)
                    .eq(ChatLog::getRole, "user")
                    .ge(ChatLog::getCreateTime, dayStart));
            ChatLog first = chatLogMapper.selectOne(new LambdaQueryWrapper<ChatLog>()
                    .eq(ChatLog::getUserId, userId)
                    .orderByAsc(ChatLog::getCreateTime)
                    .last("LIMIT 1"));
            data.put("total", total);
            data.put("today", today);
            data.put("todayUser", todayUser);
            data.put("todayBot", Math.max(0, today - todayUser));
            data.put("firstTime", first == null || first.getCreateTime() == null ? null : first.getCreateTime().toString());
            data.put("daily", chatLogMapper.selectDailyCounts(userId, 14));
            data.put("hours", chatLogMapper.selectHourCounts(userId));

            data.put("memoryActive", memoryMapper.selectCount(new LambdaQueryWrapper<BotMemory>()
                    .eq(BotMemory::getUserId, userId).eq(BotMemory::getArchived, BotMemory.NOT_ARCHIVED)));
            data.put("memoryArchived", memoryMapper.selectCount(new LambdaQueryWrapper<BotMemory>()
                    .eq(BotMemory::getUserId, userId).eq(BotMemory::getArchived, BotMemory.ARCHIVED)));
            data.put("achievements", achievementMapper.selectCount(new LambdaQueryWrapper<BotAchievement>()
                    .eq(BotAchievement::getUserId, userId)));

            BotStateLog last = stateLogMapper.selectOne(new LambdaQueryWrapper<BotStateLog>()
                    .eq(BotStateLog::getUserId, userId)
                    .orderByDesc(BotStateLog::getCreatedAt)
                    .last("LIMIT 1"));
            data.put("affection", last == null ? null : last.getAffection());

            data.put("galleryCount", galleryService.listRecent(60).size());
            resp.put("success", true);
            resp.put("data", data);
        } catch (Exception e) {
            log.warn("仪表盘统计失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "统计失败（表还没建或数据库没连上？见 sql/qqbot_schema.sql）");
        }
        return resp;
    }
}
