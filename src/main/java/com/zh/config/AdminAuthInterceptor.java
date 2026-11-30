package com.zh.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 后台接口的密钥校验。
 *
 * <p>未配置密钥时直接放行，是为了让本地调试无需额外配置；
 * 公网部署时则必须在配置里显式设置，否则整个后台将无保护。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminAuthInterceptor implements HandlerInterceptor {

    public static final String HEADER = "X-Admin-Key";

    private final QQBotProperties botProperties;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        String expected = botProperties.getAdminKey();
        if (expected == null || expected.isBlank()) {
            return true;
        }
        String got = request.getHeader(HEADER);

        if (got == null || got.isBlank()) {
            got = request.getParameter("adminKey");
        }
        if (expected.equals(got)) {
            return true;
        }
        log.warn("后台请求鉴权失败: uri={} ip={}", request.getRequestURI(), request.getRemoteAddr());
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"needAuth\":true,\"msg\":\"后台密钥缺失或错误\"}");
        return false;
    }
}
