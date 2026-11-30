package com.zh.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 博客公开 API 跨域（example.com 前台与 8080 同源由 nginx 反代；本地开发静态站直连 8080 需放行）。
 * 放行 GET + POST：公开写接口（留言/许愿）是浏览器 fetch 调用的——现代浏览器对同源 POST
 * 也带 Origin 头，只放 GET 会让 Spring CorsFilter 把同源 POST 一并拒成 "Invalid CORS request"
 * （2026-11-10 实锤：许愿墙网页端许愿自上线起即因此 403，curl/QQ bot 侧无 Origin 才一直没暴露）。
 * 写接口真正的防线在限频/清洗/敏感词，不在 CORS；管理写接口仍只走 /api/admin/**（X-Admin-Key）。
 */
@Configuration
public class BlogCorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/blog/**")
                .allowedOrigins("*")
                .allowedMethods("GET", "POST")
                .maxAge(3600);
    }
}
