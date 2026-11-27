package com.zwbd.agentnexus.security;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetailsService;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AgentAuthoringAuthorizationTest {
    @AfterEach
    void clearIdentity() { SecurityContextHolder.clearContext(); }

    @Test
    void deviceOnlyCredentialCannotAuthorBusinesses() throws Exception {
        check("/api/v1/sdui/mcp/authoring", false, 403);
    }

    @Test
    void authoringCredentialCanUseBothDedicatedSurfaces() throws Exception {
        check("/api/v1/sdui/mcp/authoring", true, 200);
        check("/api/v1/sdui/agent-authoring/save_business", true, 200);
    }

    @Test
    void authoringCredentialStillCannotUseManagementOrDeploymentEndpoints() throws Exception {
        check("/api/v1/sdui/businesses/biz1", true, 403);
        check("/api/v1/sdui/deployments", true, 403);
        check("/api/v1/sdui/agent-tokens", true, 403);
        check("/api/v1/sdui/agent-authoring-other/save_business", true, 403);
    }

    @Test
    void deploymentPermissionDoesNotGrantEditingOrRawManagement() throws Exception {
        check("/api/v1/sdui/mcp/deployment", false, true, 200);
        check("/api/v1/sdui/agent-deployment/deploy_business", false, true, 200);
        check("/api/v1/sdui/mcp/authoring", false, true, 403);
        check("/api/v1/sdui/deployments", false, true, 403);
        check("/api/v1/sdui/editor-assistant/proposals", false, true, 403);
    }

    @Test
    void authoringPermissionDoesNotGrantDeploymentOrResourcePreparation() throws Exception {
        check("/api/v1/sdui/mcp/deployment", true, false, 403);
        check("/api/v1/sdui/agent-deployment/sync_material", true, false, 403);
        check("/api/v1/sdui/agent-deployment-other/deploy_business", false, true, 403);
    }

    private void check(String path, boolean grant, int status) throws Exception {
        check(path, grant, false, status);
    }

    private void check(String path, boolean grant, boolean deployment, int status) throws Exception {
        SecurityContextHolder.clearContext();
        AgentTokenService tokens = mock(AgentTokenService.class);
        when(tokens.identity("anx_test")).thenReturn(Optional.of(new AgentTokenService.Identity("alice", "client1", grant, deployment)));
        var filter = new JwtRequestFilter(mock(UserDetailsService.class), mock(JwtUtil.class), tokens);
        var request = new MockHttpServletRequest("POST", path);
        request.setServletPath(path);
        request.addHeader("Authorization", "Bearer anx_test");
        request.addHeader("X-Space-Id", "bob");
        var response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);
        filter.doFilter(request, response, chain);
        assertThat(response.getStatus()).isEqualTo(status);
        if (status == 200) {
            verify(chain).doFilter(request, response);
            assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("alice");
        } else verifyNoInteractions(chain);
    }
}
