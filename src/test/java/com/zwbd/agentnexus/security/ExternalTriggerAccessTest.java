package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.controller.ExternalTriggerController;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import com.zwbd.agentnexus.sdui.orchestration.trigger.ExternalTriggerService;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerOutcome;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ExternalTriggerController.class)
@ContextConfiguration(classes = {SecurityConfig.class, JwtRequestFilter.class, ExternalTriggerController.class})
class ExternalTriggerAccessTest {
    @Autowired MockMvc mvc;
    @MockBean JwtUtil jwtUtil;
    @MockBean AgentTokenService agentTokens;
    @MockBean ExternalTriggerService triggers;
    @MockBean InteractionTokenPort tokens;
    @MockBean DeviceTenantScope tenants;
    @MockBean PlatformUserService users;

    @AfterEach
    void clear() { GlobalContext.clear(); }

    @Test
    void invalidCredentialIsRejectedByEndpointWithoutPlatformLogin() throws Exception {
        when(tokens.resolveExternal("invalid")).thenReturn(Optional.empty());
        mvc.perform(post("/api/v1/sdui/businesses/business/triggers/notice")
                        .contentType("application/json").content("{\"credential\":\"invalid\",\"values\":{}}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value(TriggerOutcome.Codes.UNKNOWN_CREDENTIAL));
        verifyNoInteractions(triggers, tenants);
    }

    @Test
    void validCredentialUsesDeviceOwnerAndReturnsInstallationFailure() throws Exception {
        when(tokens.resolveExternal("test-credential")).thenReturn(Optional.of(
                new InteractionTokenPort.TokenContext("device", "business", "deployment", null)));
        when(tenants.callWith(eq("device"), any())).thenAnswer(call -> {
            GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
            try { return ((Supplier<?>) call.getArgument(1)).get(); }
            finally { GlobalContext.clear(); }
        });
        when(users.require("owner")).thenReturn(new PlatformUserService.UserView(
                "owner", "Owner", true, null, null, null, false, 1, 1));
        when(triggers.accept(eq("business"), eq("notice"), eq("test-credential"), eq("request"), eq(Map.of())))
                .thenAnswer(call -> {
                    org.junit.jupiter.api.Assertions.assertEquals("owner", GlobalContext.getUserId());
                    return new TriggerOutcome.Rejected(TriggerOutcome.Codes.INSTANCE_NOT_APPLIED, 409,
                            "尚未安装", List.of());
                });
        mvc.perform(post("/api/v1/sdui/businesses/business/triggers/notice")
                        .contentType("application/json")
                        .content("{\"credential\":\"test-credential\",\"idempotencyKey\":\"request\",\"values\":{}}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value(TriggerOutcome.Codes.INSTANCE_NOT_APPLIED));
    }

    @Test
    void publicTriggerDoesNotExposeManagementOrOtherMethods() throws Exception {
        mvc.perform(get("/api/v1/sdui/businesses/business/triggers/notice"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/sdui/businesses/business"))
                .andExpect(status().isUnauthorized());
    }
}
