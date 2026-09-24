package com.zwbd.agentnexus.common.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * @Author: wnli
 * @Date: 2025/11/24 10:08
 * @Desc:
 * 通用拦截器：自动从 SecurityContext 提取用户身份注入 GlobalContext，
 * 同时兼容 X-Space-Id header（向后兼容旧前端）。
 *
 * <p><b>匿名认证不是身份。</b> Spring Security 默认会为未认证请求装一个
 * {@code AnonymousAuthenticationToken}，它的 {@code isAuthenticated()} 返回 {@code true}、名字是
 * {@code anonymousUser}。若照单全收，所有免鉴权接口都会落进一个名叫 {@code anonymousUser} 的租户，
 * 而"确实没有身份"这一情形在别处（设备 WebSocket 线程、定时任务）一律退化成
 * {@code GlobalContext.DEFAULT_USER_ID} = {@code default}。两个名字描述同一件事却不相等，于是
 * "HTTP 写、设备线程读"的链路必然落空——部署记录写进 {@code anonymousUser}，设备上报后按
 * {@code default} 查，报"找不到活动部署"。而且它还会顶掉下面的 {@code X-Space-Id} 兜底，
 * 让那段兼容逻辑永远不生效。</p>
 */
@Component
public class GlobalContextInterceptor implements HandlerInterceptor {

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        // 1. 优先从 JWT SecurityContext 提取用户名作为隔离键；匿名占位身份不算身份
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated()
                && !(auth instanceof AnonymousAuthenticationToken)
                && StringUtils.hasText(auth.getName())) {
            GlobalContext.set(GlobalContext.KEY_USER_ID, auth.getName());
        }

        // 2. 兼容旧前端：X-Space-Id header 作为 fallback
        if (!StringUtils.hasText(GlobalContext.getString(GlobalContext.KEY_USER_ID))) {
            String spaceId = request.getHeader("X-Space-Id");
            if (StringUtils.hasText(spaceId)) {
                GlobalContext.set(GlobalContext.KEY_USER_ID, spaceId);
            }
        }

        // 3. 核心参数兜底逻辑：如果仍然没有用户标识，设为默认
        if (!StringUtils.hasText(GlobalContext.getString(GlobalContext.KEY_USER_ID))) {
            GlobalContext.set(GlobalContext.KEY_USER_ID, GlobalContext.DEFAULT_USER_ID);
        }

        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        GlobalContext.clear(); // 务必清理，防止线程池复用导致的数据串台
    }
}
