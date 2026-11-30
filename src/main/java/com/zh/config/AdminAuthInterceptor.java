package com.zh.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 后台管理鉴权拦截器（adminKey，PLAN 部署 §安全）：
 * 覆盖 /api/admin/**（配置读写）与 /api/wechat/**（微信登录触发）。
 * adminKey 留空时不校验（仅限本机调试）；公网/服务器部署必须在后台设置密钥。
 * 密钥经 ConfigController 热生效，改完立即用新密钥，无需重启。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminAuthInterceptor implements HandlerInterceptor {

    /** 前端请求头名（admin.html 统一带上） */
    public static final String HEADER = "X-Admin-Key";

    private final QQBotProperties botProperties;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String expected = botProperties.getAdminKey();
        if (expected == null || expected.isBlank()) {
            return true; // 未设置密钥：不校验（与 alert-token 同一套约定）
        }
        String got = request.getHeader(HEADER);
        // 附加 query 参数通道（?adminKey=...）：供 <img src> 等无法自定义请求头的场景（画廊图片）
        if (got == null || got.isBlank()) {
            got = request.getParameter("adminKey");
        }
        if (expected.equals(got)) {
            return true;
        }
        log.warn("🚫 后台请求鉴权失败: uri={} ip={}", request.getRequestURI(), request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"needAuth\":true,\"msg\":\"后台密钥缺失或错误\"}");
        return false;
    }
}
