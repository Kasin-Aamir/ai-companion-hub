package com.zh.controller;

import com.zh.service.BlogCommentService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 博客留言管理 API（写作台 editor.html「留言管理」板块用）。
 * 归属 /api/admin/blog/comments/** 复用 AdminAuthInterceptor 的 X-Admin-Key 鉴权。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/blog/comments")
public class BlogCommentAdminController {

    private final BlogCommentService commentService;

    public BlogCommentAdminController(BlogCommentService commentService) {
        this.commentService = commentService;
    }

    /** 管理列表（含已隐藏）：GET /api/admin/blog/comments?target=&q=&page=&size= */
    @GetMapping
    public Map<String, Object> list(@RequestParam(name = "target", required = false) String target,
                                    @RequestParam(name = "q", required = false) String q,
                                    @RequestParam(name = "page", defaultValue = "1") int page,
                                    @RequestParam(name = "size", defaultValue = "30") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            result.put("success", true);
            result.putAll(commentService.listForAdmin(target, q, page, size));
        } catch (Exception e) {
            log.warn("[blog-comment] 管理列表查询失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "留言表未建？先导入 sql/blog_comment.sql");
        }
        return result;
    }

    /** 显示/隐藏切换：POST /api/admin/blog/comments/hide?id=&hidden=true|false */
    @PostMapping("/hide")
    public Map<String, Object> hide(@RequestParam(name = "id") long id,
                                    @RequestParam(name = "hidden") boolean hidden) {
        Map<String, Object> result = new LinkedHashMap<>();
        int r = commentService.setHidden(id, hidden);
        if (r < 0) {
            result.put("success", false);
            result.put("msg", "留言不存在");
            return result;
        }
        result.put("success", true);
        result.put("msg", hidden ? "已隐藏" : "已恢复显示");
        result.put("hidden", r);
        return result;
    }

    /** 管理员回复（每条留言仅一次）：POST /api/admin/blog/comments/reply?id=&content= */
    @PostMapping("/reply")
    public Map<String, Object> reply(@RequestParam(name = "id") long id,
                                     @RequestParam(name = "content") String content) {
        Map<String, Object> result = new LinkedHashMap<>();
        int r = commentService.reply(id, content);
        if (r == 0) {
            result.put("success", true);
            result.put("msg", "已回复 ▸ 一次性来回，不能改");
            return result;
        }
        String msg;
        switch (r) {
            case -1:  msg = "留言不存在"; break;
            case -2:  msg = "回复内容不能为空且不超过 300 字"; break;
            case -3:  msg = "这条已经回复过了，一个来回到此为止"; break;
            case -4:  msg = "回复里不用贴链接哦"; break;
            case -5:  msg = "回复含不合适的内容，换个说法试试"; break;
            default:  msg = "回复失败";
        }
        result.put("success", false);
        result.put("msg", msg);
        return result;
    }

    /** 抹除内容（昵称保留，正文换成抽象已删除文案）：POST /api/admin/blog/comments/tombstone?id= */
    @PostMapping("/tombstone")
    public Map<String, Object> tombstone(@RequestParam(name = "id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean existed = commentService.tombstone(id);
        result.put("success", true);
        result.put("msg", existed ? "内容已抹除，昵称保留" : "留言不存在（可能已删）");
        return result;
    }

    /** 删除（物理删除）：POST /api/admin/blog/comments/delete?id= */
    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestParam(name = "id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        boolean existed = commentService.delete(id);
        result.put("success", true);
        result.put("msg", existed ? "已删除" : "留言不存在（可能已删）");
        return result;
    }
}
