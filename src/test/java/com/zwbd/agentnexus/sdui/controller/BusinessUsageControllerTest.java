package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.AppProjection;
import com.zwbd.agentnexus.sdui.orchestration.deploy.BusinessUsageQueryService.InstanceProjection;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class BusinessUsageControllerTest {

    @Test
    void listsInstalledApplications() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        when(usage.applications()).thenReturn(List.of(new AppProjection("app-1", "Walkie", "Talk to peers",
                List.of("d-1"), java.time.LocalDateTime.parse("2026-10-10T10:00:00"))));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage))
                .setMessageConverters(new org.springframework.http.converter.json.MappingJackson2HttpMessageConverter(
                        org.springframework.http.converter.json.Jackson2ObjectMapperBuilder.json()
                                .featuresToDisable(com.fasterxml.jackson.databind.SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                                .build()))
                .build();

        mvc.perform(get("/api/v1/sdui/ai/apps"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].businessId").value("app-1"))
                .andExpect(jsonPath("$.data[0].description").value("Talk to peers"))
                .andExpect(jsonPath("$.data[0].deviceIds[0]").value("d-1"))
                .andExpect(jsonPath("$.data[0].latestDeploymentAt").value("2026-10-10T10:00:00"));
    }

    @Test
    void returnsNotFoundWhenInstanceIsNotInstalled() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        when(usage.instance("app-1", "d-1")).thenReturn(Optional.empty());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();

        mvc.perform(get("/api/v1/sdui/ai/apps/app-1/instances/d-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40400))
                .andExpect(jsonPath("$.message").value("installed business instance not found: app-1 / d-1"));
    }

    @Test
    void returnsRuntimeInstanceProjection() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        var instance = new InstanceProjection("app-1", "Walkie", "dep-1", "d-1", true,
                List.of("d-2"), Map.of("device", "d-1"),
                List.of(new BusinessUsageQueryService.TriggerProjection("say", "say", List.of())));
        when(usage.instance("app-1", "d-1")).thenReturn(Optional.of(instance));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();

        mvc.perform(get("/api/v1/sdui/ai/apps/app-1/instances/d-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.online").value(true))
                .andExpect(jsonPath("$.data.targets[0]").value("d-2"))
                .andExpect(jsonPath("$.data.triggers[0].name").value("say"));
    }

    @Test
    void exportsStaticTemplateWithBlankCredential() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        var export = new BusinessUsageQueryService.ExportProjection("app-1", "Walkie", "Talk", "tenant-1",
                "EXTERNAL", "Fill credential", List.of(new BusinessUsageQueryService.ExportInstance(
                "d-1", "POST", "/api/v1/sdui/businesses/app-1/triggers/{triggerName}",
                "GET", "/api/v1/sdui/runs/{runId}", "",
                List.of(new BusinessUsageQueryService.TriggerProjection("say", "say", List.of())))));
        when(usage.export("app-1")).thenReturn(Optional.of(export));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();

        mvc.perform(get("/api/v1/sdui/ai/apps/app-1/export"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.authentication").value("EXTERNAL"))
                .andExpect(jsonPath("$.data.tenantId").value("tenant-1"))
                .andExpect(jsonPath("$.data.instances[0].method").value("POST"))
                .andExpect(jsonPath("$.data.instances[0].credential").value(""))
                .andExpect(jsonPath("$.data.instances[0].resultMethod").value("GET"))
                .andExpect(jsonPath("$.data.instances[0].resultEndpoint").value("/api/v1/sdui/runs/{runId}"))
                .andExpect(jsonPath("$.data.instances[0].triggers[0].name").value("say"));
    }
    @Test
    void deploymentExportReportsMissingDeploymentRatherThanMissingInstalledApplication() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        when(usage.exportDeployment("dep-1")).thenReturn(Optional.empty());
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();
        mvc.perform(get("/api/v1/sdui/deployments/dep-1/export"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40400))
                .andExpect(jsonPath("$.message").value("deployment not found: dep-1"));
    }

    @Test
    void deploymentExportReportsInvalidSnapshotOrStoppedState() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        when(usage.exportDeployment("dep-1")).thenThrow(new IllegalStateException("此部署没有外部触发器"));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();
        mvc.perform(get("/api/v1/sdui/deployments/dep-1/export"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(40900))
                .andExpect(jsonPath("$.message").value("此部署没有外部触发器"));
    }

    @Test
    void exportsTemplateOfTheRequestedDeployment() throws Exception {
        BusinessUsageQueryService usage = mock(BusinessUsageQueryService.class);
        var exported = new BusinessUsageQueryService.ExportProjection("app-1", "Frozen dashboard", "Talk", "tenant-1",
                "EXTERNAL", "Fill credential", List.of(new BusinessUsageQueryService.ExportInstance(
                "d-1", "POST", "/api/v1/sdui/businesses/app-1/triggers/{triggerName}",
                "GET", "/api/v1/sdui/runs/{runId}", "", List.of())));
        when(usage.exportDeployment("dep-1")).thenReturn(Optional.of(exported));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new BusinessUsageController(usage)).build();
        mvc.perform(get("/api/v1/sdui/deployments/dep-1/export"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(20000))
                .andExpect(jsonPath("$.data.name").value("Frozen dashboard"))
                .andExpect(jsonPath("$.data.instances[0].deviceId").value("d-1"));
    }

}
