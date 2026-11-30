package com.zh.service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * 博客订阅源纯函数（RSS 2.0 + sitemap.xml，2026-11-06）。
 * <p>
 * 输入直接吃 {@link BlogService#listPublished} 的 items（slug/title/summary/publishedAt），
 * 无 IO 无 Spring（铁律⑤），单测 {@code BlogFeedTest} 锁边界：特殊字符转义、缺日期、空列表。
 * base 一律由调用方从请求头拼（scheme://host），本类不感知部署域名（铁律④地址可配精神）。
 */
public final class BlogFeed {

    private static final DateTimeFormatter RFC822 =
            DateTimeFormatter.ofPattern("EEE, dd MMM yyyy HH:mm:ss Z", java.util.Locale.US);

    private BlogFeed() {
    }

    /** XML 特殊字符转义（& 优先，防双重转义） */
    public static String escapeXml(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }

    /** ISO 日期（yyyy-MM-dd 或 ISO LocalDateTime 串）→ RFC-822（RSS pubDate 规范），解析失败返回 null */
    public static String toRfc822(String dateStr) {
        if (dateStr == null || dateStr.isBlank()) {
            return null;
        }
        try {
            LocalDate d = LocalDate.parse(dateStr.trim().substring(0, 10));
            ZonedDateTime t = (d.atStartOfDay(ZoneId.of("Asia/Shanghai")));
            return t.format(RFC822);
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 拼 RSS 2.0。posts 为 BlogService.listPublished 的 items（slug/title/summary/category/publishedAt）。
     * base 形如 https://example.com（末尾不带斜杠也可，内部归一）。
     */
    public static String buildRss(String base, List<Map<String, Object>> posts) {
        String site = normalizeBase(base);
        StringBuilder sb = new StringBuilder(2048);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
          .append("<rss version=\"2.0\">\n<channel>\n")
          .append("<title>").append(escapeXml("LINGHEAR LAB · 幽幽的博客")).append("</title>\n")
          .append("<link>").append(escapeXml(site)).append("/</link>\n")
          .append("<description>").append(escapeXml("赛博女仆幽幽主人的技术日志与日常")).append("</description>\n")
          .append("<language>zh-cn</language>\n")
          .append("<generator>qqbot-bot</generator>\n");
        if (posts != null) {
            for (Map<String, Object> p : posts) {
                String slug = str(p.get("slug"));
                if (slug.isBlank()) {
                    continue;
                }
                sb.append("<item>\n")
                  .append("<title>").append(escapeXml(str(p.get("title")))).append("</title>\n")
                  .append("<link>").append(escapeXml(site)).append("/post.html?slug=")
                  .append(escapeXml(slug)).append("</link>\n")
                  .append("<guid isPermaLink=\"true\">").append(escapeXml(site)).append("/post.html?slug=")
                  .append(escapeXml(slug)).append("</guid>\n")
                  .append("<description>").append(escapeXml(str(p.get("summary")))).append("</description>\n");
                if (p.get("category") != null && !String.valueOf(p.get("category")).isBlank()) {
                    sb.append("<category>").append(escapeXml(str(p.get("category")))).append("</category>\n");
                }
                String pub = toRfc822(str(p.get("publishedAt")));
                if (pub != null) {
                    sb.append("<pubDate>").append(pub).append("</pubDate>\n");
                }
                sb.append("</item>\n");
            }
        }
        sb.append("</channel>\n</rss>\n");
        return sb.toString();
    }

    /**
     * 拼 sitemap.xml：三个静态页（/、/blog.html、/about.html）+ 每篇文章的 post 页。
     * lastmod 取文章 updatedAt/publishedAt 的日期部分，缺省今天。
     */
    public static String buildSitemap(String base, List<Map<String, Object>> posts) {
        String site = normalizeBase(base);
        StringBuilder sb = new StringBuilder(1024);
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
          .append("<urlset xmlns=\"http://www.sitemaps.org/schemas/sitemap/0.9\">\n");
        // 静态页全收录：旧版主要页 + v2 新版全套（T28，2026-11-07；2026-11-10 清掉已下线的
        // music.html、补 log/tools/board 三页）。
        // 文章详情只收旧版 post.html?slug= 作为规范 URL，避免 v2/post.html 重复内容；
        // editor.html（管理台）与 404.html 不进 sitemap。
        for (String path : new String[]{
                "/", "/blog.html", "/about.html", "/archives.html", "/friends.html",
                "/v2/", "/v2/blog.html", "/v2/games.html", "/v2/wish.html",
                "/v2/youyou.html", "/v2/now.html", "/v2/archives.html", "/v2/friends.html",
                "/v2/about.html", "/v2/post.html", "/v2/log.html", "/v2/tools.html", "/v2/board.html"}) {
            sb.append("<url><loc>").append(escapeXml(site)).append(path).append("</loc></url>\n");
        }
        if (posts != null) {
            for (Map<String, Object> p : posts) {
                String slug = str(p.get("slug"));
                if (slug.isBlank()) {
                    continue;
                }
                String lastmod = lastmodOf(p);
                sb.append("<url><loc>").append(escapeXml(site)).append("/post.html?slug=")
                  .append(escapeXml(slug)).append("</loc>");
                if (lastmod != null) {
                    sb.append("<lastmod>").append(lastmod).append("</lastmod>");
                }
                sb.append("</url>\n");
            }
        }
        sb.append("</urlset>\n");
        return sb.toString();
    }

    /** sitemap lastmod：publishedAt 日期部分（items 里只带 publishedAt），拿不到就 null */
    static String lastmodOf(Map<String, Object> p) {
        Object v = p.get("publishedAt");
        if (v == null) {
            return null;
        }
        String s = String.valueOf(v);
        try {
            return s.length() >= 10 ? LocalDate.parse(s.substring(0, 10)).toString() : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** 归一 base：去尾部斜杠；空/null 落 https://example.com（部署域名，铁律④默认值可覆盖语义） */
    static String normalizeBase(String base) {
        if (base == null || base.isBlank()) {
            return "https://example.com";
        }
        String b = base.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private static String str(Object o) {
        return o == null ? "" : String.valueOf(o);
    }
}
