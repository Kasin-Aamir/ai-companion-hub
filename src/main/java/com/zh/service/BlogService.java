package com.zh.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.zh.entity.BlogPost;
import com.zh.mapper.BlogPostMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 博客文章服务（example.com）。
 * 纯逻辑（摘要提取/标签解析/slug 校验生成）为 static 方法便于单测（铁律⑤）；
 * 查询失败（如表未建）向上抛，由 Controller 统一兜成 {success:false}，不影响 bot 主链路。
 */
@Slf4j
@Service
public class BlogService {

    /** 列表摘要最大长度（字符） */
    public static final int SUMMARY_MAX = 120;
    /** 标签数量上限 */
    public static final int TAG_MAX_COUNT = 8;
    /** 单标签长度上限 */
    public static final int TAG_MAX_LEN = 20;

    private final BlogPostMapper mapper;

    public BlogService(BlogPostMapper mapper) {
        this.mapper = mapper;
    }

    /* ==================== 纯逻辑（static，单测覆盖） ==================== */

    /**
     * 从 Markdown 提取纯文本摘要：去代码块/图片/标题符/ emphasis/链接语法/引用符/HTML 标签，
     * 压缩空白后截断（超长补 …）。空安全：null/空白返回空串。
     */
    public static String extractSummary(String md, int maxLen) {
        if (md == null || md.isBlank()) return "";
        String s = md;
        s = s.replaceAll("(?s)```.*?```", " ");          // 围栏代码块
        s = s.replaceAll("(?s)`([^`]*)`", "$1");         // 行内代码（保留内容）
        s = s.replaceAll("(?s)!\\[[^\\]]*\\]\\([^)]*\\)", " "); // 图片
        s = s.replaceAll("(?s)\\[([^\\]]*)\\]\\([^)]*\\)", "$1"); // 链接（保留文字）
        s = s.replaceAll("(?s)<[^>]+>", " ");            // HTML 标签
        s = s.replaceAll("(?m)^#{1,6}\\s*", "");         // 标题符
        s = s.replaceAll("(?m)^\\s{0,3}>\\s?", "");      // 引用符
        s = s.replaceAll("(?m)^\\s*[-*+]\\s+", "");      // 无序列表符
        s = s.replaceAll("(?m)^\\s*\\d+\\.\\s+", "");    // 有序列表符
        s = s.replace("*", "").replace("_", "")          // emphasis 残留
             .replace("#", "").replace(">", "");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > maxLen) {
            s = s.substring(0, maxLen) + "…";
        }
        return s;
    }

    /** 标签 CSV → 去重去空列表（裁剪空白、剔除超长项、限 TAG_MAX_COUNT 个） */
    public static List<String> parseTags(String csv) {
        if (csv == null || csv.isBlank()) return List.of();
        Set<String> seen = new LinkedHashSet<>();
        for (String raw : csv.split("[,，、;；]")) {
            String t = raw.trim();
            if (t.isEmpty() || t.length() > TAG_MAX_LEN) continue;
            seen.add(t);
            if (seen.size() >= TAG_MAX_COUNT) break;
        }
        return List.copyOf(seen);
    }

    /**
     * slug 合法性：仅小写字母/数字/连字符，1~128 位，不以连字符开头结尾。
     * 公开路由按 slug 查详情，必须收紧（防注入/防怪路径）。
     */
    public static boolean isValidSlug(String slug) {
        if (slug == null || slug.isEmpty() || slug.length() > 128) return false;
        return slug.matches("[a-z0-9](?:[a-z0-9-]*[a-z0-9])?");
    }

    /** 由标题生成 slug：仅保留 ASCII 字母数字序列以 - 连接；结果为空则回退 post-日期-随机 */
    public static String generateSlug(String title) {
        String base = title == null ? "" : title;
        StringBuilder sb = new StringBuilder();
        boolean dash = false;
        for (char c : base.toLowerCase().toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                dash = false;
            } else if (!dash && sb.length() > 0) {
                sb.append('-');
                dash = true;
            }
        }
        String s = sb.toString();
        if (s.endsWith("-")) s = s.substring(0, s.length() - 1);
        if (s.length() > 100) s = s.substring(0, 100);
        if (s.endsWith("-")) s = s.substring(0, s.length() - 1);
        if (!isValidSlug(s)) {
            s = "post-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                    + "-" + ThreadLocalRandom.current().nextInt(100, 999);
        }
        return s;
    }

    /** 分类清洗：空白回退"未分类"，截断到 50 字符 */
    public static String sanitizeCategory(String category) {
        if (category == null || category.isBlank()) return "未分类";
        String c = category.trim();
        return c.length() > 50 ? c.substring(0, 50) : c;
    }

    /* ==================== DB 操作 ==================== */

    /** 公开分页列表（仅 PUBLISHED，置顶优先再按发布时间倒序），附带分类计数。手动分页（项目无分页插件，LIMIT 参数为清洗后整数无注入面） */
    public Map<String, Object> listPublished(int page, int size, String category, String tag) {
        return listPublished(page, size, category, tag, null);
    }

    /** 同上，带关键词 q：命中标题或标签（LIKE，转义通配符）；q 空白等价不过滤 */
    public Map<String, Object> listPublished(int page, int size, String category, String tag, String q) {
        int p = Math.max(1, page);
        int sz = Math.min(Math.max(1, size), 50);
        long offset = (long) (p - 1) * sz;
        LambdaQueryWrapper<BlogPost> base = publishedWrapper(category, tag, q);
        Long total = mapper.selectCount(base);
        List<BlogPost> rows = mapper.selectList(publishedWrapper(category, tag, q)
                .orderByDesc(BlogPost::getSticky)
                .orderByDesc(BlogPost::getPublishedAt)
                .last("LIMIT " + offset + "," + sz));
        List<Map<String, Object>> posts = new ArrayList<>();
        for (BlogPost post : rows) {
            posts.add(toItem(post));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total == null ? 0 : total);
        result.put("page", p);
        result.put("size", sz);
        result.put("posts", posts);
        result.put("categories", countCategories());
        return result;
    }

    /** 仅 PUBLISHED + category/tag/q 筛选。每次新建 wrapper（不复用，防两段 ORDER BY，同 MemoryService 惯例） */
    private LambdaQueryWrapper<BlogPost> publishedWrapper(String category, String tag, String q) {
        LambdaQueryWrapper<BlogPost> qw = new LambdaQueryWrapper<BlogPost>()
                .eq(BlogPost::getStatus, BlogPost.STATUS_PUBLISHED)
                .eq(category != null && !category.isBlank(), BlogPost::getCategory, category)
                .apply(tag != null && !tag.isBlank(), "FIND_IN_SET({0}, tags)", tag == null ? "" : tag.trim());
        if (q != null && !q.isBlank()) {
            String kw = escapeLike(q.trim());
            qw.and(w -> w.like(BlogPost::getTitle, kw).or().like(BlogPost::getTags, kw));
        }
        return qw;
    }

    /** LIKE 通配符转义（% _ \），防用户输入 % 全表匹配走样；仅用于 like() 参数 */
    public static String escapeLike(String raw) {
        if (raw == null) return "";
        return raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    /** 按 slug 查公开详情（仅 PUBLISHED），并原子 +1 浏览量 */
    public BlogPost getPublishedBySlug(String slug) {
        BlogPost post = mapper.selectOne(new LambdaQueryWrapper<BlogPost>()
                .eq(BlogPost::getSlug, slug)
                .eq(BlogPost::getStatus, BlogPost.STATUS_PUBLISHED));
        if (post != null) {
            mapper.update(null, new LambdaUpdateWrapper<BlogPost>()
                    .eq(BlogPost::getId, post.getId())
                    .setSql("view_count = view_count + 1"));
        }
        return post;
    }

    /** 各分类已发布文章计数（首页/列表侧栏用） */
    public List<Map<String, Object>> countCategories() {
        List<BlogPost> all = mapper.selectList(new LambdaQueryWrapper<BlogPost>()
                .select(BlogPost::getCategory)
                .eq(BlogPost::getStatus, BlogPost.STATUS_PUBLISHED));
        Map<String, Long> counts = new LinkedHashMap<>();
        for (BlogPost p : all) {
            counts.merge(p.getCategory() == null ? "未分类" : p.getCategory(), 1L, Long::sum);
        }
        List<Map<String, Object>> list = new ArrayList<>();
        counts.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue(), a.getValue()))
                .forEach(e -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("name", e.getKey());
                    m.put("count", e.getValue());
                    list.add(m);
                });
        return list;
    }

    /** 列表项裁剪：不传正文（减流量），summary 为空时从正文提取 */
    private Map<String, Object> toItem(BlogPost post) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("slug", post.getSlug());
        m.put("title", post.getTitle());
        m.put("summary", post.getSummary() == null || post.getSummary().isBlank()
                ? extractSummary(post.getContentMd(), SUMMARY_MAX) : post.getSummary());
        m.put("category", post.getCategory());
        m.put("tags", parseTags(post.getTags()));
        m.put("sticky", post.getSticky());
        m.put("viewCount", post.getViewCount());
        m.put("publishedAt", post.getPublishedAt() == null ? null
                : post.getPublishedAt().toLocalDate().toString());
        return m;
    }
}
