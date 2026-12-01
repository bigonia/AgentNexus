package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts;
import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.audio.AudioStreamService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import com.zwbd.agentnexus.security.AgentTokenService;
import org.junit.jupiter.api.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TerminalSceneRuntimeTest {
    final TerminalSceneStore store = mock(TerminalSceneStore.class);
    final CapabilityQueryService capabilities = mock(CapabilityQueryService.class);
    final BusinessConfigService configs = mock(BusinessConfigService.class);
    final BusinessDeploymentStore deployments = mock(BusinessDeploymentStore.class);
    final PrimaryViewPublisher views = mock(PrimaryViewPublisher.class);
    final AudioStreamService audio = mock(AudioStreamService.class);
    final DeviceTaskExecutor tasks = new DeviceTaskExecutor(new V2ProtocolProperties());
    final TerminalSceneRegistry registry = new TerminalSceneRegistry(store, capabilities);
    TerminalSceneService service;
    final PrimaryViewPublisher.SavedView original = new PrimaryViewPublisher.SavedView(Map.of("text", "original"), null, null, null);

    @BeforeEach void setup() {
        GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("owner",null,List.of()));
        when(store.settings("device")).thenReturn(new TerminalSceneStore.Settings(true,null,List.of(),"nav"));
        when(capabilities.device("device")).thenReturn(Optional.of(new CapabilityDeviceDirectory.DeviceSummary("device")));
        when(capabilities.online("device")).thenReturn(true);
        when(views.capture("device")).thenReturn(original);
        when(views.restore(eq("device"), nullable(String.class), any())).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        when(views.deliver(eq("device"),any(),nullable(String.class))).thenReturn(PlatformRequestService.Outcome.success());
        when(configs.refreshProjection("device")).thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        DeviceTenantScope tenant = new DeviceTenantScope() {
            public String ownerOf(String id) { return "owner"; }
            public <T> T callWith(String id, Supplier<T> work) {
                String previous = GlobalContext.getString(GlobalContext.KEY_USER_ID);
                GlobalContext.set(GlobalContext.KEY_USER_ID,"owner");
                try { return work.get(); } finally { GlobalContext.set(GlobalContext.KEY_USER_ID,previous); }
            }
            public void runWith(String id,Runnable work) { callWith(id,()->{work.run();return null;}); }
        };
        service = new TerminalSceneService(store,registry,configs,deployments,capabilities,views,tasks,tenant,
                mock(FlowRuntimePorts.DeviceWork.class),audio,mock(JdbcTemplate.class),mock(AgentTokenService.class));
    }
    @AfterEach void cleanup() { tasks.shutdown();GlobalContext.clear();SecurityContextHolder.clearContext(); }

    private com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot installHomeDemo() {
        var plan = mock(com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan.class, RETURNS_DEEP_STUBS);
        when(plan.triggers().initializationFlowKey()).thenReturn("init");
        var deployment = new com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot(
                "home-install", "home_demo", "active",
                new com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings("device", List.of()),
                Map.of("name", "首页演示"), Map.of("device", plan), Map.of(), null, null);
        when(deployments.activeAppliedOfDevice("device")).thenReturn(List.of(deployment));
        when(deployments.find(deployment.id())).thenReturn(Optional.of(deployment));
        return deployment;
    }

    @Test void homeMenuEntryStartsInstalledFullHomeWithoutPlaceholder() {
        var home = installHomeDemo();
        var runtime = mock(com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort.class);
        service.setDeploymentRuntime(runtime);

        var status = service.enter("device", "home", false);

        assertThat(status.currentScene()).isEqualTo(home.id());
        assertThat(status.primaryScene()).isEqualTo(home.id());
        verify(runtime).executeInitialization(home, "device");
        verify(views, never()).deliver(anyString(), any(), nullable(String.class));
    }

    @Test void reconnectStartsInstalledFullHome() {
        var home = installHomeDemo();
        var runtime = mock(com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentRuntimePort.class);
        service.setDeploymentRuntime(runtime);

        service.ready(new DeviceRuntimeReadyEvent("device", true));

        assertThat(service.configuredPrimary("device")).isEqualTo(home.id());
        verify(runtime).executeInitialization(home, "device");
        verify(views, never()).deliver(anyString(), any(), nullable(String.class));
    }

    private void expire() {
        Map<?,?> pages = (Map<?,?>) ReflectionTestUtils.getField(service,"temporaryPages");
        pages.values().forEach(page -> ReflectionTestUtils.setField(page,"deadline",1L));
        service.expire();
        tasks.submit("device","barrier",()->true).join();
    }

    @Test void ordinaryCommandsDoNotCreateOrRefreshBusinessConfiguration() {
        when(audio.hasResourcePlayback("device")).thenReturn(true);
        assertThat(service.presentation("device",()->"first")).isEqualTo("first");
        assertThat(service.presentation("device",()->"second")).isEqualTo("second");
        verifyNoInteractions(configs);
        assertThat(service.status("device").scenes()).isEmpty();
    }
    @Test void replacingTemporaryPageKeepsOriginalSnapshotAndRestoresItOnce() {
        service.beginTemporary("device");service.finishTemporary("device",true,10);
        service.beginTemporary("device");service.finishTemporary("device",true,20);
        expire();
        verify(views,times(1)).capture("device");
        verify(views,times(1)).restore("device",null,original);
        service.expire();tasks.submit("device","barrier",()->true).join();
        verify(views,times(1)).restore("device",null,original);
    }
    @Test void laterPageCommandInvalidatesOldTemporaryRestore() {
        service.beginTemporary("device");service.finishTemporary("device",true,10);
        registry.viewAccepted("device","new-business-page");
        expire();
        verify(views,never()).restore(anyString(),nullable(String.class),any());
    }
    @Test void readyShowsSelectionWithoutExecutingBusinessInitialization() {
        service.ready(new DeviceRuntimeReadyEvent("device",true));
        assertThat(service.status("device").currentScene()).isEqualTo(TerminalSceneRegistry.HOME);
        verify(views).deliver(eq("device"),any(),eq(TerminalSceneRegistry.HOME_RULE));
    }
    @Test void openingPersistentApplicationDiscardsEarlierTemporaryRestore() {
        service.beginTemporary("device");
        service.finishTemporary("device", true, 10);
        service.retainPresentation("device");
        expire();
        verify(views, never()).restore(anyString(), nullable(String.class), any());
    }

    @Test void homeDirectlyShowsAllApplicationsWithoutAnIntermediateBusinessMenu() {
        var interactions = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime.class);
        service.setInteractions(interactions);
        when(interactions.hasEntries("device")).thenReturn(true);
        service.clearPresentation("device");
        verify(interactions).showHomeEntries("device");
        verifyNoInteractions(views);
    }

    @Test void everyReconnectRestoresTheUnifiedApplicationHomeImmediately() {
        var interactions = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime.class);
        service.setInteractions(interactions);
        when(interactions.hasEntries("device")).thenReturn(true);

        service.ready(new DeviceRuntimeReadyEvent("device", true));
        service.ready(new DeviceRuntimeReadyEvent("device", true));
        when(interactions.foreground("device")).thenReturn(true);
        service.projectionApplied(new TerminalProjectionAppliedEvent("device"));
        tasks.submit("device", "barrier", () -> true).join();

        verify(interactions, times(2)).showHomeEntries("device");
        verifyNoInteractions(views);
    }

    @Test void applicationProjectionDoesNotReplaceTheOpenApplicationLauncher() {
        var interactions = mock(com.zwbd.agentnexus.sdui.workflow.WorkflowInteractionRuntime.class);
        service.setInteractions(interactions);
        service.clearPresentation("device");
        clearInvocations(views);
        when(interactions.foreground("device")).thenReturn(true);

        service.projectionApplied(new TerminalProjectionAppliedEvent("device"));
        tasks.submit("device", "barrier", () -> true).join();

        verifyNoInteractions(views);
    }

    @Test void businessProjectionStillRefreshesHomeWhenNoApplicationIsOpen() {
        service.projectionApplied(new TerminalProjectionAppliedEvent("device"));
        tasks.submit("device", "barrier", () -> true).join();

        verify(views).deliver(eq("device"), any(), eq(TerminalSceneRegistry.HOME_RULE));
    }

}
