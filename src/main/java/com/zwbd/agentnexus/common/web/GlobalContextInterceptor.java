package com.zwbd.agentnexus.common.web;

import com.zwbd.agentnexus.security.PlatformAccess;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/** API tenant identity comes exclusively from authenticated credentials. */
@Component
public class GlobalContextInterceptor implements HandlerInterceptor {

    private final DeviceOwnershipQuery ownership;

    public GlobalContextInterceptor(DeviceOwnershipQuery ownership) {
        this.ownership = ownership;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        GlobalContext.clear();
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && !(auth instanceof AnonymousAuthenticationToken)) {
            GlobalContext.set(GlobalContext.KEY_USER_ID, auth.getName());
            // Administrators see every device, but its private data must be read in the owner's scope.
            if (PlatformAccess.isAdmin()) {
                Object variables = request.getAttribute(org.springframework.web.servlet.HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
                if (variables instanceof java.util.Map<?, ?> paths && paths.get("deviceId") instanceof String deviceId) {
                    ownership.findOwnership(deviceId).ifPresent(owner ->
                            GlobalContext.set(GlobalContext.KEY_USER_ID, owner.ownerUserId()));
                }
            }
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        GlobalContext.clear();
    }
}
