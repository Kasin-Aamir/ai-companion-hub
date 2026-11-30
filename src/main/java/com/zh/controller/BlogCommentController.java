package com.zh.controller;

import com.zh.entity.BlogComment;
import com.zh.service.BlogCommentService;
import com.zh.service.CommentRejectException;
import jakarta.servlet.http.HttpServletRequest;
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
 * 博客访客留言公开 API（example.com v2 前台调用，nginx /api/ 反代，无需鉴权）。
 * 文章评论与留言板共用：target=文章 slug 为文章评论，target 缺省/空 = 留言板。
 * 表未建等异常统一兜成 {success:false}，不影响 bot 主链路；写接口带 IP 滑窗限频。
 * 独立模块：/api/blog/comments/**，不依赖 blog_post。
 */
@Slf4j
@RestController
@RequestMapping("/api/blog/comments")
public class BlogCommentController {

    private final BlogCommentService commentService;

    public BlogCommentController(BlogCommentService commentService) {
        this.commentService = commentService;
    }

    /** 留言列表（分页，时间倒序，只出可见）：GET /api/blog/comments?target=slug&page=1&size=20，target 缺省=留言板 */
    @GetMapping
    public Map<String, Object> list(@RequestParam(name = "target", required = false) String target,
                                    @RequestParam(name = "page", defaultValue = "1") int page,
                                    @RequestParam(name = "size", defaultValue = "20") int size) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            // target 只做形态清洗：null/空 → 留言板；非法形态直接回空列表语义的 success:false
            String t = BlogCommentService.sanitizeTarget(target);
            if (t == null) {
                result.put("success", false);
                result.put("msg", "非法的文章标识");
                return result;
            }
            result.put("success", true);
            result.putAll(commentService.list(t, page, size));
        } catch (Exception e) {
            log.warn("[blog-comment] 列表查询失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "留言板暂不可用");
        }
        return result;
    }

    /** 发留言：POST /api/blog/comments {target?, nickname?, content}；限频/敏感词/外链/重复 → 友好拒绝 */
    @PostMapping
    public Map<String, Object> add(@RequestBody Map<String, String> body, HttpServletRequest request) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String nickname = body == null ? null : body.get("nickname");
            String content = body == null ? null : body.get("content");
            String ip = BlogCommentService.resolveIp(
                    request.getHeader("X-Forwarded-For"), request.getRemoteAddr());
            BlogComment c = commentService.add(body == null ? null : body.get("target"), nickname, content, ip);
            result.put("success", true);
            result.put("comment", Map.of(
                    "id", c.getId(),
                    "nickname", c.getNickname(),
                    "content", c.getContent(),
                    "likeCount", c.getLikeCount(),
                    "createdAt", c.getCreatedAt() == null ? "" : c.getCreatedAt().toLocalDate().toString()));
        } catch (CommentRejectException e) {
            result.put("success", false);
            result.put("msg", e.getMessage());
        } catch (Exception e) {
            log.warn("[blog-comment] 留言写入失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "留言板暂不可用");
        }
        return result;
    }

    /** 点赞 +1：POST /api/blog/comments/{id}/like */
    @PostMapping("/{id}/like")
    public Map<String, Object> like(@PathVariable("id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            long count = commentService.like(id);
            if (count < 0) {
                result.put("success", false);
                result.put("msg", "留言不存在");
                return result;
            }
            result.put("success", true);
            result.put("likeCount", count);
        } catch (Exception e) {
            log.warn("[blog-comment] 点赞失败 id={}: {}", id, e.getMessage());
            result.put("success", false);
            result.put("msg", "留言板暂不可用");
        }
        return result;
    }
}
