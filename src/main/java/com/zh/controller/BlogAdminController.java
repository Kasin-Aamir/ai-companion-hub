package com.zh.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.zh.entity.BlogPost;
import com.zh.mapper.BlogPostMapper;
import com.zh.service.BlogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 博客管理 API（admin WebUI「博客」板块用）。
 * 归属 /api/admin/** 复用 AdminAuthInterceptor 的 X-Admin-Key 鉴权。
 * 返回沿用项目惯例直接 Map（{success, msg, ...}），无统一包装。
 */
@Slf4j
@RestController
@RequestMapping("/api/admin/blog")
public class BlogAdminController {

    private final BlogPostMapper mapper;

    public BlogAdminController(BlogPostMapper mapper) {
        this.mapper = mapper;
    }

    /** 管理列表（全部状态，含草稿，按更新时间倒序，限 200 条防刷爆后台） */
    @GetMapping("/list")
    public Map<String, Object> list(@RequestParam(name = "q", required = false) String q) {
        Map<String, Object> result = new LinkedHashMap<>();
        LambdaQueryWrapper<BlogPost> qw = new LambdaQueryWrapper<BlogPost>()
                .orderByDesc(BlogPost::getUpdatedAt)
                .last("LIMIT 200");
        if (q != null && !q.isBlank()) {
            qw.and(w -> w.like(BlogPost::getTitle, q.trim()).or().like(BlogPost::getSlug, q.trim()));
        }
        List<BlogPost> rows = mapper.selectList(qw);
        List<Map<String, Object>> posts = new java.util.ArrayList<>();
        for (BlogPost p : rows) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", p.getId());
            m.put("slug", p.getSlug());
            m.put("title", p.getTitle());
            m.put("category", p.getCategory());
            m.put("tags", p.getTags());
            m.put("status", p.getStatus());
            m.put("sticky", p.getSticky());
            m.put("viewCount", p.getViewCount());
            m.put("publishedAt", p.getPublishedAt() == null ? null : p.getPublishedAt().toString());
            m.put("updatedAt", p.getUpdatedAt() == null ? null : p.getUpdatedAt().toString());
            posts.add(m);
        }
        result.put("success", true);
        result.put("posts", posts);
        return result;
    }

    /** 管理详情（含正文，编辑器回填用） */
    @GetMapping("/detail")
    public Map<String, Object> detail(@RequestParam(name = "id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        BlogPost p = mapper.selectById(id);
        if (p == null) {
            result.put("success", false);
            result.put("msg", "文章不存在");
            return result;
        }
        result.put("success", true);
        result.put("post", p);
        return result;
    }

    /** 新建/更新（有 id 即更新）。发布动作 = status 传 PUBLISHED；首次发布落 publishedAt */
    @PostMapping("/save")
    public Map<String, Object> save(@RequestBody Map<String, Object> body) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            String title = str(body.get("title"));
            String contentMd = str(body.get("contentMd"));
            if (title.isBlank()) {
                result.put("success", false);
                result.put("msg", "标题不能为空");
                return result;
            }
            if (contentMd.isBlank()) {
                result.put("success", false);
                result.put("msg", "正文不能为空");
                return result;
            }
            BlogPost p;
            Object idObj = body.get("id");
            if (idObj != null && !String.valueOf(idObj).isBlank()) {
                p = mapper.selectById(Long.parseLong(String.valueOf(idObj)));
                if (p == null) {
                    result.put("success", false);
                    result.put("msg", "文章不存在");
                    return result;
                }
            } else {
                p = new BlogPost();
                p.setStatus(BlogPost.STATUS_DRAFT);
                p.setSticky(0);
                p.setViewCount(0);
                p.setCreatedAt(LocalDateTime.now());
            }

            // slug：显式传了则校验唯一+格式，没传则首建时按标题生成
            String slug = str(body.get("slug"));
            if (!slug.isBlank()) {
                if (!BlogService.isValidSlug(slug)) {
                    result.put("success", false);
                    result.put("msg", "slug 只能是小写字母/数字/连字符");
                    return result;
                }
                BlogPost exist = mapper.selectOne(new LambdaQueryWrapper<BlogPost>().eq(BlogPost::getSlug, slug));
                if (exist != null && !exist.getId().equals(p.getId())) {
                    result.put("success", false);
                    result.put("msg", "slug 已被占用：" + slug);
                    return result;
                }
                p.setSlug(slug);
            } else if (p.getSlug() == null || p.getSlug().isBlank()) {
                p.setSlug(uniqueSlug(title));
            }

            p.setTitle(title.trim());
            p.setSummary(str(body.get("summary")));
            p.setCategory(BlogService.sanitizeCategory(str(body.get("category"))));
            p.setTags(str(body.get("tags")));
            p.setContentMd(contentMd);
            p.setSticky(Boolean.TRUE.equals(body.get("sticky")) ? 1 : 0);
            String status = str(body.get("status"));
            boolean publish = BlogPost.STATUS_PUBLISHED.equals(status);
            boolean unpublish = BlogPost.STATUS_DRAFT.equals(status);
            if (publish || unpublish) {
                if (publish && !BlogPost.STATUS_PUBLISHED.equals(p.getStatus())) {
                    p.setPublishedAt(LocalDateTime.now());
                }
                p.setStatus(publish ? BlogPost.STATUS_PUBLISHED : BlogPost.STATUS_DRAFT);
            }

            if (p.getId() == null) {
                mapper.insert(p);
            } else {
                mapper.updateById(p);
            }
            result.put("success", true);
            result.put("msg", "已保存");
            result.put("id", p.getId());
            result.put("slug", p.getSlug());
        } catch (NumberFormatException e) {
            result.put("success", false);
            result.put("msg", "id 格式错误");
        } catch (Exception e) {
            log.warn("[blog] 保存失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "保存失败（博客表未建？先导入 sql/blog.sql）");
        }
        return result;
    }

    /** 删除（个人博客，物理删除） */
    @PostMapping("/delete")
    public Map<String, Object> delete(@RequestParam(name = "id") long id) {
        Map<String, Object> result = new LinkedHashMap<>();
        mapper.deleteById(id);
        result.put("success", true);
        result.put("msg", "已删除");
        return result;
    }

    /** slug 唯一化：base 冲突时追加 -2/-3…（生成路径不查库，冲突极少，逐次重试即可） */
    private String uniqueSlug(String title) {
        String base = BlogService.generateSlug(title);
        String candidate = base;
        int n = 2;
        while (mapper.selectCount(new LambdaQueryWrapper<BlogPost>().eq(BlogPost::getSlug, candidate)) > 0) {
            candidate = base + "-" + n++;
        }
        return candidate;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
