package com.zwbd.agentnexus.security;

import org.springframework.security.core.context.SecurityContextHolder;

public final class PlatformAccess {
    private PlatformAccess() { }

    public static boolean isAdmin() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream().anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
    }
}
