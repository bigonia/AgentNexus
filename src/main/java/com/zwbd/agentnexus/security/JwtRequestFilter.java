package com.zwbd.agentnexus.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * @Author: wnli
 * @Date: 2025/10/15 15:11
 * @Desc:
 */
@Component
public class JwtRequestFilter extends OncePerRequestFilter {

    private final UserDetailsService userDetailsService;
    private final JwtUtil jwtUtil;
    private final AgentTokenService agentTokens;

    public JwtRequestFilter(UserDetailsService userDetailsService, JwtUtil jwtUtil, AgentTokenService agentTokens) {
        this.userDetailsService = userDetailsService;
        this.jwtUtil = jwtUtil;
        this.agentTokens = agentTokens;
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // Stateless authentication must also be established when MVC dispatches
        // a completed CompletableFuture on a different servlet thread.
        return false;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        final String authorizationHeader = request.getHeader("Authorization");

        String username = null;
        String jwt = null;

        if (authorizationHeader != null && authorizationHeader.startsWith("Bearer ")) {
            jwt = authorizationHeader.substring(7);
            if (jwt.startsWith("anx_")) {
                String path = request.getServletPath();
                var identity = agentTokens.identity(jwt);
                if (identity.isEmpty()) {
                    reject(response, 401, "invalid_agent_token");
                    return;
                }
                boolean deviceAccess = path.equals("/api/v1/sdui/agent")
                        || path.startsWith("/api/v1/sdui/agent/") || path.equals("/api/v1/sdui/mcp/agent");
                boolean authoringAccess = path.equals("/api/v1/sdui/agent-authoring")
                        || path.startsWith("/api/v1/sdui/agent-authoring/");
                boolean deploymentAccess = path.equals("/api/v1/sdui/agent-deployment")
                        || path.startsWith("/api/v1/sdui/agent-deployment/");
                if (!deviceAccess && !(authoringAccess && identity.get().authoring())
                        && !(deploymentAccess && identity.get().deployment())) {
                    reject(response, 403, "agent_token_scope");
                    return;
                }
                var authentication = new UsernamePasswordAuthenticationToken(identity.get().owner(), null,
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_AGENT_USER")));
                authentication.setDetails("agent:" + identity.get().clientId());
                SecurityContextHolder.getContext().setAuthentication(authentication);
                chain.doFilter(request, response);
                return;
            }
            try {
                username = jwtUtil.extractUsername(jwt);
            } catch (io.jsonwebtoken.JwtException | IllegalArgumentException e) {
                reject(response, 401, "invalid_or_expired_token");
                return;
            }
        }

        if (username != null && SecurityContextHolder.getContext().getAuthentication() == null) {
            UserDetails userDetails;
            try { userDetails = this.userDetailsService.loadUserByUsername(username); }
            catch (org.springframework.security.core.userdetails.UsernameNotFoundException error) {
                reject(response, 401, "invalid_platform_identity");
                return;
            }
            if (jwtUtil.validateToken(jwt, userDetails)) {
                UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken(
                        userDetails, null, userDetails.getAuthorities());
                token.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));
                SecurityContextHolder.getContext().setAuthentication(token);
            }
        }
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, int status, String error) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"ok\":false,\"error\":\"" + error + "\"}");
    }
}
