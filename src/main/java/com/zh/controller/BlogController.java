package com.zh.controller;

import com.zh.entity.BlogPost;
import com.zh.service.BlogFeed;
import com.zh.service.BlogService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 博客公开 API（example.com 前台调用，nginx /api/ 反代，无需鉴权）。
 * 只读 + 只出 PUBLISHED；表未建等异常统一兜成 {success:false}，不影响 bot 主链路。
 */
@Slf4j
@RestController
@RequestMapping("/api/blog")
public class BlogController {

    private final BlogService blogService;

    public BlogController(BlogService blogService) {
        this.blogService = blogService;
    }

    /** 公开文章列表：分页 + 分类/标签筛选 + 关键词搜索（/api/blog/posts?page=1&size=10&category=&tag=&q=） */
    @GetMapping("/posts")
    public Map<String, Object> list(@RequestParam(name = "page", defaultValue = "1") int page,
                                    @RequestParam(name = "size", defaultValue = "10") int size,
                                    @RequestParam(name = "category", required = false) String category,
                                    @RequestParam(name = "tag", required = false) String tag,
                                    @RequestParam(name = "q", required = false) String q) {
        Map<String, Object> result = new LinkedHashMap<>();
        try {
            Map<String, Object> data = blogService.listPublished(page, size, category, tag, q);
            result.put("success", true);
            result.putAll(data);
        } catch (Exception e) {
            log.warn("[blog] 公开列表查询失败: {}", e.getMessage());
            result.put("success", false);
            result.put("msg", "博客暂不可用");
        }
        return result;
    }

    /** 公开文章详情（按 slug，仅 PUBLISHED；读取即计浏览量） */
    @GetMapping("/posts/{slug}")
    public Map<String, Object> detail(@PathVariable("slug") String slug) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (!BlogService.isValidSlug(slug)) {
            result.put("success", false);
            result.put("msg", "非法的文章标识");
            return result;
        }
        try {
            BlogPost post = blogService.getPublishedBySlug(slug);
            if (post == null) {
                result.put("success", false);
                result.put("msg", "文章不存在或未发布");
                return result;
            }
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("slug", post.getSlug());
            data.put("title", post.getTitle());
            data.put("summary", post.getSummary());
            data.put("category", post.getCategory());
            data.put("tags", BlogService.parseTags(post.getTags()));
            data.put("contentMd", post.getContentMd());
            data.put("viewCount", post.getViewCount());
            data.put("publishedAt", post.getPublishedAt() == null ? null
                    : post.getPublishedAt().toLocalDate().toString());
            result.put("success", true);
            result.put("post", data);
        } catch (Exception e) {
            log.warn("[blog] 详情查询失败 slug={}: {}", slug, e.getMessage());
            result.put("success", false);
            result.put("msg", "博客暂不可用");
        }
        return result;
    }

    /** RSS 2.0 订阅源（最新 20 篇）；base 从请求头拼，不感知部署域名 */
    @GetMapping(value = "/rss.xml", produces = "application/rss+xml;charset=UTF-8")
    public String rss(jakarta.servlet.http.HttpServletRequest request) {
        try {
            Map<String, Object> data = blogService.listPublished(1, 20, null, null);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> posts = (List<Map<String, Object>>) data.getOrDefault("posts", List.of());
            return BlogFeed.buildRss(baseUrl(request), posts);
        } catch (Exception e) {
            log.warn("[blog] RSS 生成失败: {}", e.getMessage());
            return BlogFeed.buildRss(baseUrl(request), List.of());
        }
    }

    /** sitemap.xml：静态页 + 全部已发布文章（上限 200，防恶意刷量也不至于漏站） */
    @GetMapping(value = "/sitemap.xml", produces = "application/xml;charset=UTF-8")
    public String sitemap(jakarta.servlet.http.HttpServletRequest request) {
        try {
            Map<String, Object> data = blogService.listPublished(1, 200, null, null);
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> posts = (List<Map<String, Object>>) data.getOrDefault("posts", List.of());
            return BlogFeed.buildSitemap(baseUrl(request), posts);
        } catch (Exception e) {
            log.warn("[blog] sitemap 生成失败: {}", e.getMessage());
            return BlogFeed.buildSitemap(baseUrl(request), List.of());
        }
    }

    /** scheme://host[:port]（本机调试带端口，反代后是 https://example.com） */
    private static String baseUrl(jakarta.servlet.http.HttpServletRequest request) {
        String host = request.getHeader("X-Forwarded-Host");
        if (host == null || host.isBlank()) {
            host = request.getServerName() + (request.getServerPort() == 80 || request.getServerPort() == 443
                    ? "" : ":" + request.getServerPort());
        }
        String proto = request.getHeader("X-Forwarded-Proto");
        if (proto == null || proto.isBlank()) {
            proto = request.getScheme();
        }
        return proto + "://" + host;
    }
}
