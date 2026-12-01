package com.zwbd.agentnexus.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.config.annotation.authentication.configuration.AuthenticationConfiguration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * @Author: wnli
 * @Date: 2025/10/15 15:10
 * @Desc:
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {


    // 1. 定义内存中的用户
    @Bean
    public UserDetailsService userDetailsService() {
        UserDetails admin = User.builder()
                .username("admin")
                .password(passwordEncoder().encode("admin123")) // 密码必须加密
                .roles("ADMIN", "editor")
                .build();
        // Resource users are managed independently and cannot log into the platform yet.
        return new InMemoryUserDetailsManager(admin);
    }

    // 2. 定义密码编码器
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    // 3. 暴露 AuthenticationManager 以便在 Controller 中使用
    @Bean
    public AuthenticationManager authenticationManager(AuthenticationConfiguration authConfig) throws Exception {
        return authConfig.getAuthenticationManager();
    }

    // 4. 配置安全过滤链
    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, JwtRequestFilter jwtRequestFilter) throws Exception {
        http.csrf(csrf -> csrf.disable())
                .cors(org.springframework.security.config.Customizer.withDefaults())
                .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> {
                    response.setStatus(401);
                    response.setContentType("application/json;charset=UTF-8");
                    response.getWriter().write("{\"ok\":false,\"error\":\"authentication_required\"}");
                }))
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(jakarta.servlet.DispatcherType.ERROR).permitAll()
                        .requestMatchers(org.springframework.web.cors.CorsUtils::isPreFlightRequest).permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST, "/api/auth/login").permitAll()
                        .requestMatchers(request -> "GET".equals(request.getMethod())
                                && ("/".equals(request.getServletPath())
                                    || "/ws/sdui/v2".equals(request.getServletPath()))
                                && "websocket".equalsIgnoreCase(request.getHeader("Upgrade")))
                        .permitAll()
                        .requestMatchers(org.springframework.http.HttpMethod.POST,
                                "/api/v1/sdui/businesses/*/triggers/*",
                                "/api/v1/sdui/apps/*/entries/*/invoke", "/api/v1/sdui/apps/*/runs/*/query",
                                "/api/v1/sdui/apps/*/artifacts/upload", "/api/v1/sdui/apps/*/artifacts/*/content",
                                "/api/v1/sdui/processing/worker/claim", "/api/v1/sdui/processing/worker/renew", "/api/v1/sdui/processing/worker/complete").permitAll()
                        .requestMatchers("/api/v1/admin/**").hasRole("ADMIN")
                        .requestMatchers("/api/v1/sdui/mcp/agent")
                        .hasRole("AGENT_USER")
                        .requestMatchers("/api/v1/sdui/agent", "/api/v1/sdui/agent/**",
                                "/api/v1/sdui/agent-authoring/**", "/api/v1/sdui/agent-deployment/**")
                        .hasAnyRole("ADMIN", "AGENT_USER")
                        .anyRequest().hasRole("ADMIN")
                )
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        // Use the filter instance that was injected into the method parameters.
        http.addFilterBefore(jwtRequestFilter, UsernamePasswordAuthenticationFilter.class);

        return http.build();
    }
}
