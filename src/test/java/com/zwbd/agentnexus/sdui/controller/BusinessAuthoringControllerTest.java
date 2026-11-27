package com.zwbd.agentnexus.sdui.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.agent.BusinessAuthoringService;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BusinessAuthoringControllerTest {
    private final BusinessAuthoringService service = mock(BusinessAuthoringService.class);
    private final com.zwbd.agentnexus.sdui.agent.AgentDeploymentService deployment = mock(com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessAuthoringController(service, deployment, new com.zwbd.agentnexus.sdui.agent.AgentToolTransport(new ObjectMapper()))).build();

    @Test
    void httpConflictUsesRealStatusAndStableError() throws Exception {
        when(service.execute(eq("save_business"), anyMap())).thenThrow(new BusinessDefinitionEditConflictException("biz1"));
        mvc.perform(post("/api/v1/sdui/agent-authoring/save_business").contentType("application/json").content("{}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.error").value("revision_conflict"));
    }

    @Test
    void mcpConflictIsAToolErrorWithStructuredContent() throws Exception {
        when(service.execute(eq("save_business"), anyMap())).thenThrow(new BusinessDefinitionEditConflictException("biz1"));
        mvc.perform(post("/api/v1/sdui/mcp/authoring").contentType("application/json")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"tools/call\",\"params\":{\"name\":\"save_business\",\"arguments\":{}}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.structuredContent.error").value("revision_conflict"));
    }

    @Test
    void successfulReadHasEquivalentHttpAndMcpResult() throws Exception {
        when(service.execute(eq("list_businesses"), anyMap())).thenReturn(List.of());
        mvc.perform(post("/api/v1/sdui/agent-authoring/list_businesses").contentType("application/json").content("{}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ok").value(true)).andExpect(jsonPath("$.result").isArray());
        mvc.perform(post("/api/v1/sdui/mcp/authoring").contentType("application/json")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"list_businesses\"}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(false))
                .andExpect(jsonPath("$.result.structuredContent.result").isArray());
    }

    @Test
    void invalidMcpArgumentsNeverExecuteATool() throws Exception {
        mvc.perform(post("/api/v1/sdui/mcp/authoring").contentType("application/json")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"save_business\",\"arguments\":[]}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.error.code").value(-32602));
        verifyNoInteractions(service);
    }
    @Test
    void deploymentFailureIncludesRecoveryIdentityOnBothSurfaces() throws Exception {
        when(deployment.execute(eq("deploy_business"), anyMap())).thenThrow(
                new com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure("installation_result_unknown", 409,
                        "query deployment", java.util.Map.of("requestId", "req", "deploymentId", "dep")));
        mvc.perform(post("/api/v1/sdui/agent-deployment/deploy_business").contentType("application/json").content("{}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.detail.deploymentId").value("dep"));
        mvc.perform(post("/api/v1/sdui/mcp/deployment").contentType("application/json")
                        .content("{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/call\",\"params\":{\"name\":\"deploy_business\",\"arguments\":{}}}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.result.isError").value(true))
                .andExpect(jsonPath("$.result.structuredContent.detail.requestId").value("req"));
    }

}
