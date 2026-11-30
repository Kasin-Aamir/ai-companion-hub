package com.zh.controller;

import com.zh.entity.BlogWish;
import com.zh.service.BlogWishService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 博客许愿墙公开 API（example.com v2 前台调用，nginx /api/ 反代，无需鉴权）。
 * 查/发/祝福三接口；表未建等异常统一兜成 {success:false}，不影响 bot 主链路。
 * 独立模块：/api/blog/wishes/**，不依赖 blog_post。
 */
@Slf4j
@RestController
@RequestMapping("/api/blog/wishes")
public class BlogWishController {

    private final BlogWishService wishService;

    public BlogWishController(BlogWishService wishService) {
        this.wishService = wishService;
    }

    /** 愿望列表（分页，时间倒序）：GET /api/blog/wishes?page=1&size=50 */
    @GetMapping
    public Map<String, Object> list(@RequestParam(name = "page", defaultValue = "1") int page,
                                    @RequestParam(name = "size", defaultValue = "50") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.put("success", true);
            result.putAll(wishService.list(page, size));
        } catch (Exception e) {
            log.warn("[blog-wish] 列表查询失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "许愿墙暂不可用");
        }
        return result;
    }

    /** 许愿：POST /api/blog/wishes {nickname, content, color}；内容空/超长回 success:false */
    @PostMapping
    public Map<String, Object> add(@RequestBody Map<String, String> body) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            BlogWish w = wishService.add(
                    body == null ? null : body.get("nickname"),
                    body == null ? null : body.get("content"),
                    body == null ? null : body.get("color"));
            if (w == null) {
                result.put("success", false);
                result.put("msg", "愿望内容不能为空且不超过 " + BlogWishService.CONTENT_MAX + " 字");
                return result;
            }
            result.put("success", true);
            result.put("wish", Map.of(
                    "id", w.getId(),
                    "nickname", w.getNickname(),
                    "content", w.getContent(),
                    "color", w.getColor(),
                    "blessCount", w.getBlessCount(),
                    "createdAt", w.getCreatedAt() == null ? "" : w.getCreatedAt().toLocalDate().toString()));
        } catch (Exception e) {
            log.warn("[blog-wish] 许愿写入失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "许愿墙暂不可用");
        }
        return result;
    }

    /** 祝福 +1：POST /api/blog/wishes/{id}/bless */
    @PostMapping("/{id}/bless")
    public Map<String, Object> bless(@PathVariable("id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            long count = wishService.bless(id);
            if (count < 0) {
                result.put("success", false);
                result.put("msg", "愿望不存在");
                return result;
            }
            result.put("success", true);
            result.put("blessCount", count);
        } catch (Exception e) {
            log.warn("[blog-wish] 祝福失败 id={}: {}", id, e.getMessage());
            result.put("success", false);
            result.put("msg", "许愿墙暂不可用");
        }
        return result;
    }
}
