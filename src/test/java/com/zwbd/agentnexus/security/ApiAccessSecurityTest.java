package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.sdui.agent.AgentAccessProperties;
import com.zwbd.agentnexus.sdui.controller.AgentAccessConfigController;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AgentAccessConfigController.class)
@org.springframework.test.context.ContextConfiguration(classes = {SecurityConfig.class, JwtRequestFilter.class, AgentAccessConfigController.class})
class ApiAccessSecurityTest {
    @Autowired MockMvc mvc;
    @MockBean JwtUtil jwtUtil;
    @MockBean AgentTokenService tokens;
    @MockBean AgentAccessProperties properties;

    @ParameterizedTest
    @ValueSource(strings = {"/api/v1/sdui/devices", "/api/v1/sdui/runs/run-id",
            "/api/v1/sdui/agent-access/config", "/v3/api-docs", "/swagger-ui/index.html", "/"})
    void anonymousRequestsCannotReadManagementOrDocumentation(String path) throws Exception {
        mvc.perform(get(path).header("X-Space-Id", "admin"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void agentCredentialCannotReadManagementConfig() throws Exception {
        when(tokens.identity("anx_test")).thenReturn(Optional.of(
                new AgentTokenService.Identity("owner", "client", true, true)));
        mvc.perform(get("/api/v1/sdui/agent-access/config").header("Authorization", "Bearer anx_test"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.error").value("agent_token_scope"));
    }

    @Test
    void revokedAgentCredentialIsRejected() throws Exception {
        when(tokens.identity("anx_revoked")).thenReturn(Optional.empty());
        mvc.perform(get("/api/v1/sdui/agent/devices").header("Authorization", "Bearer anx_revoked"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void platformLoginCanReadConfiguredEndpoints() throws Exception {
        when(jwtUtil.extractUsername("login-jwt")).thenReturn("admin");
        when(jwtUtil.validateToken(org.mockito.ArgumentMatchers.eq("login-jwt"),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
        AgentAccessProperties config = new AgentAccessProperties();
        config.setPublicBaseUrl("https://sdui.wavelets.cn");
        when(properties.endpoints()).thenReturn(config.endpoints());
        mvc.perform(get("/api/v1/sdui/agent-access/config").header("Authorization", "Bearer login-jwt")
                        .header("Host", "untrusted.example"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.serviceRoot").value("https://sdui.wavelets.cn"));
    }

    @Test
    void asyncDispatchAuthenticatesPlatformCredential() throws Exception {
        when(jwtUtil.extractUsername("login-jwt")).thenReturn("admin");
        when(jwtUtil.validateToken(org.mockito.ArgumentMatchers.eq("login-jwt"),
                org.mockito.ArgumentMatchers.any())).thenReturn(true);
        AgentAccessProperties config = new AgentAccessProperties();
        config.setPublicBaseUrl("https://sdui.wavelets.cn");
        when(properties.endpoints()).thenReturn(config.endpoints());
        mvc.perform(get("/api/v1/sdui/agent-access/config")
                        .with(request -> { request.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC); return request; })
                        .header("Authorization", "Bearer login-jwt"))
                .andExpect(status().isOk());
    }

    @Test
    void asyncDispatchStillRejectsInvalidCredential() throws Exception {
        when(jwtUtil.extractUsername("expired-jwt")).thenThrow(new IllegalArgumentException("expired"));
        mvc.perform(get("/api/v1/sdui/agent-access/config")
                        .with(request -> { request.setDispatcherType(jakarta.servlet.DispatcherType.ASYNC); return request; })
                        .header("Authorization", "Bearer expired-jwt"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void deviceTokenCannotUseAuthoringWithoutGrant() throws Exception {
        when(tokens.identity("anx_device")).thenReturn(Optional.of(
                new AgentTokenService.Identity("owner", "client", false, false)));
        mvc.perform(get("/api/v1/sdui/agent-authoring/tools").header("Authorization", "Bearer anx_device"))
                .andExpect(status().isForbidden());
    }

    @Test
    void exportEndpointsUseDeploymentConfiguration() {
        AgentAccessProperties config = new AgentAccessProperties();
        config.setPublicBaseUrl("https://sdui.wavelets.cn/prefix/");
        org.junit.jupiter.api.Assertions.assertEquals("https://sdui.wavelets.cn/prefix/api/v1/sdui/mcp/agent",
                config.endpoints().get("mcp"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> config.setPublicBaseUrl("http://localhost:8080"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> config.setPublicBaseUrl("https://user:password@example.com"));
    }
}
