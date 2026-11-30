package com.zh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zh.entity.BotMemory;
import com.zh.entity.BotStateLog;
import com.zh.mapper.BotMemoryMapper;
import com.zh.mapper.BotStateLogMapper;
import com.zh.service.ImageGalleryService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 记忆树 WebUI 后台 API（admin.html「记忆画廊」板块）。
 * 归属 /api/admin/** 复用 AdminAuthInterceptor 的 X-Admin-Key 鉴权。
 * 删除沿用项目"归档不物理删除"语义（archived=1，与容量防线一致）。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin")
public class MemoryAdminController {

    private final BotMemoryMapper memoryMapper;
    private final BotStateLogMapper stateLogMapper;
    private final ImageGalleryService galleryService;
    private final com.zh.task.GamificationService gamificationService;

    public MemoryAdminController(BotMemoryMapper memoryMapper, BotStateLogMapper stateLogMapper,
                                 ImageGalleryService galleryService,
                                 com.zh.task.GamificationService gamificationService) {
        this.memoryMapper = memoryMapper;
        this.stateLogMapper = stateLogMapper;
        this.galleryService = galleryService;
        this.gamificationService = gamificationService;
    }

    /** 成就+任务总览（记忆画廊板块的 🏅 区） */
    @GetMapping("/gamification/list")
    public Map<String, Object> gamification(@RequestParam("userId") long userId) {
        Map<String, Object> resp = new HashMap<>();
        resp.put("success", true);
        resp.put("unlocked", gamificationService.unlockedCodes(userId));
        resp.put("unlockedAt", gamificationService.unlockedAtMap(userId));
        resp.put("tasks", gamificationService.todayProgress(userId));
        return resp;
    }

    /** 记忆列表：userId 必填；type 可选过滤；archived 0 在册 / 1 已归档 / 缺省全部 */
    @GetMapping("/memory/list")
    public Map<String, Object> listMemory(@RequestParam("userId") long userId,
                                          @RequestParam(value = "type", required = false) String type,
                                          @RequestParam(value = "archived", required = false) Integer archived) {
        Map<String, Object> resp = new HashMap<>();
        try {
            LambdaQueryWrapper<BotMemory> qw = new LambdaQueryWrapper<BotMemory>()
                    .eq(BotMemory::getUserId, userId)
                    .orderByDesc(BotMemory::getWeight)
                    .orderByDesc(BotMemory::getCreatedAt)
                    .last("LIMIT 500");
            if (type != null && !type.isBlank()) qw.eq(BotMemory::getMemType, type);
            if (archived != null) qw.eq(BotMemory::getArchived, archived);
            List<Map<String, Object>> rows = new ArrayList<>();
            for (BotMemory m : memoryMapper.selectList(qw)) {
                Map<String, Object> r = new HashMap<>();
                r.put("id", m.getId());
                r.put("memType", m.getMemType());
                r.put("content", m.getContent());
                r.put("tags", m.getTags());
                r.put("importance", m.getImportance());
                r.put("weight", m.getWeight());
                r.put("archived", m.getArchived());
                r.put("createdAt", m.getCreatedAt() == null ? null : m.getCreatedAt().toString());
                rows.add(r);
            }
            resp.put("success", true);
            resp.put("rows", rows);
        } catch (Exception e) {
            log.warn("记忆列表查询失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "查询失败（数据库没连上？）");
        }
        return resp;
    }

    /** 编辑记忆正文/标签/重要度/类型（绕过 saveMemory 白名单，后台人工操作） */
    @PostMapping("/memory/update")
    public Map<String, Object> updateMemory(@RequestBody Map<String, Object> body) {
        Map<String, Object> resp = new HashMap<>();
        try {
            long id = Long.parseLong(String.valueOf(body.get("id")));
            BotMemory m = memoryMapper.selectById(id);
            if (m == null) {
                resp.put("success", false);
                resp.put("msg", "记忆不存在");
                return resp;
            }
            if (body.containsKey("content")) m.setContent(String.valueOf(body.get("content")).trim());
            if (body.containsKey("tags")) m.setTags(String.valueOf(body.get("tags")).trim());
            if (body.containsKey("importance") && body.get("importance") != null && !String.valueOf(body.get("importance")).isBlank()) {
                m.setImportance(Math.max(1, Math.min(10, Integer.parseInt(String.valueOf(body.get("importance")).trim()))));
            }
            if (body.containsKey("memType") && !String.valueOf(body.get("memType")).isBlank()) {
                String t = String.valueOf(body.get("memType")).trim();
                if (!BotMemory.TYPE_EVENT.equals(t) && !BotMemory.TYPE_FACT_USER.equals(t)
                        && !BotMemory.TYPE_PROMISE.equals(t) && !BotMemory.TYPE_SELF_FLAG.equals(t)) {
                    resp.put("success", false);
                    resp.put("msg", "memType 只能是 event/fact_user/promise/self_flag");
                    return resp;
                }
                m.setMemType(t);
            }
            memoryMapper.updateById(m);
            resp.put("success", true);
        } catch (Exception e) {
            log.warn("记忆更新失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "更新失败");
        }
        return resp;
    }

    /** 归档/恢复（删除=归档，与容量防线语义一致；恢复=archived 0） */
    @PostMapping("/memory/archive")
    public Map<String, Object> archiveMemory(@RequestBody Map<String, Object> body) {
        Map<String, Object> resp = new HashMap<>();
        try {
            long id = Long.parseLong(String.valueOf(body.get("id")));
            int archived = Integer.parseInt(String.valueOf(body.getOrDefault("archived", "1")));
            memoryMapper.update(null, new LambdaUpdateWrapper<BotMemory>()
                    .eq(BotMemory::getId, id)
                    .set(BotMemory::getArchived, archived == 1 ? BotMemory.ARCHIVED : BotMemory.NOT_ARCHIVED));
            resp.put("success", true);
        } catch (Exception e) {
            log.warn("记忆归档失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "操作失败");
        }
        return resp;
    }

    /**
     * 记忆星云（力导向图数据源）：前端按 类型→标签→记忆 三层自行建节点/连线。
     * weighted=false 表示 bot_memory 缺 weight 列（未执行 P2 DDL），已自动降级旧查询，前端按无权重渲染。
     */
    @GetMapping("/memory/tree")
    public Map<String, Object> memoryTree(@RequestParam("userId") long userId) {
        Map<String, Object> resp = new HashMap<>();
        try {
            List<Map<String, Object>> rows;
            boolean weighted = true;
            try {
                rows = memoryMapper.selectNebulaRows(userId);
            } catch (Exception e) {
                if (!isUnknownColumn(e)) throw e;
                log.warn("记忆星云探测到 weight 列缺失（未执行 P2 DDL），退回旧版查询");
                weighted = false;
                rows = new ArrayList<>();
                for (BotMemory m : memoryMapper.selectList(new LambdaQueryWrapper<BotMemory>()
                        .eq(BotMemory::getUserId, userId)
                        .orderByDesc(BotMemory::getImportance)
                        .orderByDesc(BotMemory::getCreatedAt)
                        .last("LIMIT 500"))) {
                    Map<String, Object> r = new HashMap<>();
                    r.put("id", m.getId());
                    r.put("memType", m.getMemType());
                    r.put("content", m.getContent());
                    r.put("tags", m.getTags());
                    r.put("importance", m.getImportance());
                    r.put("weight", null);
                    r.put("lastAccessTime", null);
                    r.put("createdAt", m.getCreatedAt() == null ? null : m.getCreatedAt().toString());
                    r.put("archived", m.getArchived());
                    rows.add(r);
                }
            }
            resp.put("success", true);
            resp.put("weighted", weighted);
            resp.put("rows", rows);
        } catch (Exception e) {
            log.warn("记忆星云查询失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "查询失败（数据库没连上？）");
        }
        return resp;
    }

    /** 沿 cause 链找 MySQL "Unknown column"（与 MemoryService.isUnknownColumn 同策略，彼处为私有不可复用） */
    private static boolean isUnknownColumn(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            String msg = t.getMessage();
            if (msg != null && msg.contains("Unknown column")) {
                return true;
            }
        }
        return false;
    }

    /** 好感度流水（曲线数据源）：近 N 天，缺省 7 天 */
    @GetMapping("/state/history")
    public Map<String, Object> stateHistory(@RequestParam("userId") long userId,
                                            @RequestParam(value = "days", defaultValue = "7") int days) {
        Map<String, Object> resp = new HashMap<>();
        try {
            LocalDateTime since = LocalDateTime.now().minusDays(Math.max(1, Math.min(90, days)));
            List<Map<String, Object>> rows = new ArrayList<>();
            for (BotStateLog s : stateLogMapper.selectList(new LambdaQueryWrapper<BotStateLog>()
                    .eq(BotStateLog::getUserId, userId)
                    .ge(BotStateLog::getCreatedAt, since)
                    .orderByAsc(BotStateLog::getCreatedAt)
                    .last("LIMIT 2000"))) {
                Map<String, Object> r = new HashMap<>();
                r.put("affection", s.getAffection());
                r.put("delta", s.getDelta());
                r.put("kind", s.getKind());
                r.put("createdAt", s.getCreatedAt().toString());
                rows.add(r);
            }
            resp.put("success", true);
            resp.put("rows", rows);
        } catch (Exception e) {
            log.warn("好感度流水查询失败: {}", e.getMessage());
            resp.put("success", false);
            resp.put("msg", "查询失败（表还没建？见 sql/p11_state_log.sql）");
        }
        return resp;
    }

    /** 生图画廊列表（新→旧，最多 60 张） */
    @GetMapping("/gallery/list")
    public Map<String, Object> galleryList() {
        Map<String, Object> resp = new HashMap<>();
        resp.put("success", true);
        resp.put("items", galleryService.listRecent(60));
        return resp;
    }

    /** 生图画廊图片读取（白名单校验防穿越） */
    @GetMapping(value = "/gallery/file", produces = {MediaType.IMAGE_JPEG_VALUE, MediaType.IMAGE_PNG_VALUE})
    public ResponseEntity<byte[]> galleryFile(@RequestParam("path") String path) {
        java.io.File f = galleryService.resolve(path);
        if (f == null) return ResponseEntity.notFound().build();
        try {
            return ResponseEntity.ok(java.nio.file.Files.readAllBytes(f.toPath()));
        } catch (Exception e) {
            return ResponseEntity.notFound().build();
        }
    }
}
