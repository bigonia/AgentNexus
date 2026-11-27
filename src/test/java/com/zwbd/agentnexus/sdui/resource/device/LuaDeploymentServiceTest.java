package com.zwbd.agentnexus.sdui.resource.device;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncService;
import com.zwbd.agentnexus.sdui.resource.sync.ResourceSyncJobService;
import com.zwbd.agentnexus.sdui.resource.device.LuaDeploymentStore.Deployment;
import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.system.SystemCommandService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Instant;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LuaDeploymentServiceTest {
    private static final String HASH = "a".repeat(64);
    private final LuaDeploymentStore store = mock(LuaDeploymentStore.class);
    private final LuaUiService lua = mock(LuaUiService.class);
    private final DeviceResourceService devices = mock(DeviceResourceService.class);
    private final ResourceSyncService transfers = mock(ResourceSyncService.class);
    private final DeviceConnectionRegistry connections = mock(DeviceConnectionRegistry.class);
    private final SystemCommandService system = mock(SystemCommandService.class);
    private final LuaDeploymentService releases = new LuaDeploymentService(store, mock(com.zwbd.agentnexus.sdui.preview.LuaPreviewPublicationService.class), lua, devices,
            mock(ResourceCatalogService.class), mock(com.zwbd.agentnexus.sdui.resource.catalog.CustomPageLibraryService.class), transfers, mock(SdInventoryReconciler.class), connections,
            mock(DeviceTenantScope.class), system, mock(PlatformTransactionManager.class));
    private final ObjectMapper json = new ObjectMapper();

    @BeforeEach void online() { when(connections.isOnline("device")).thenReturn(true); }
    @AfterEach void close() { releases.close(); }

    private Deployment deployment(String phase, String target) {
        return new Deployment("release", "owner", "device", "request-1", "resource", target, "Lua", phase,
                "native", null, "transfer", null, null, null, Instant.now().plusSeconds(120), "lease", Instant.now(), Instant.now());
    }
    private LuaUiService.Receipt state(String mode, String hash, String boot, String runtime, boolean restart, boolean loaded) {
        var state = json.createObjectNode().put("configured", mode).put("configured_sha256", hash)
                .put("boot_sha256", boot).put("state", runtime).put("api_version", 2)
                .put("boot_complete", true).put("restart_required", restart);
        return new LuaUiService.Receipt("query", true, true, null, state, json.createObjectNode().put("state", "ready"), loaded);
    }

    @Test void existingLoadedTargetFinishesWithoutImportSelectionOrReboot() {
        when(lua.status("device")).thenReturn(state("resource", HASH, HASH, "loaded", false, true));
        var d = deployment("preparing", HASH); releases.advance(d);
        verify(store).transition(d, "active", null, 30);
        verifyNoInteractions(transfers, system); verify(lua, never()).select(anyString(), anyString());
    }
    @Test void persistsPreviousConfigurationBeforeStartingTheSharedResourceImport() {
        var receipt = state("native", null, null, "native", false, false);
        when(lua.status("device")).thenReturn(receipt);
        var transfer = mock(ResourceSyncJobService.JobView.class); when(transfer.jobId()).thenReturn("import");
        when(transfers.ensurePresent("device", "resource")).thenReturn(transfer);
        var d = deployment("preparing", HASH); releases.advance(d);
        var order = inOrder(store, transfers);
        order.verify(store).observed(d, receipt, true);
        order.verify(transfers).ensurePresent("device", "resource");
        order.verify(store).transfer(d, "import");
        order.verify(store).transition(d, "importing", null, 2);
        verifyNoInteractions(system);
    }
    @Test void savedSelectionWaitsForExplicitRestartWithoutReplayingSelect() {
        when(lua.status("device")).thenReturn(state("resource", HASH, null, "native", true, false));
        var d = deployment("selecting", HASH); releases.advance(d);
        verify(store).transition(d, "awaiting_restart", null, 15);
        verify(lua, never()).select(anyString(), anyString()); verifyNoInteractions(system);
    }
    @Test void persistsVerificationBeforeSendingTheSingleAuthorizedReboot() {
        var d = deployment("restart_requested", HASH);
        when(store.transition(d, "verifying", null, 5)).thenReturn(true);
        when(system.reboot("device")).thenReturn(CompletableFuture.completedFuture(
                com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService.Outcome.success()));
        releases.advance(d);
        var order = inOrder(store, system);
        order.verify(store).transition(d, "verifying", null, 5);
        order.verify(store).verificationDeadline(d);
        order.verify(system).reboot("device");
    }
    @Test void lostLeaseNeverSendsAReboot() {
        releases.advance(deployment("restart_requested", HASH));
        verifyNoInteractions(system);
    }
    @Test void restartRecoveryQueriesActualStateWithoutSendingAnotherReboot() {
        when(lua.status("device")).thenReturn(state("resource", HASH, HASH, "loaded", false, true));
        var d = deployment("verifying", HASH); releases.advance(d);
        verify(store).transition(d, "active", null, 30); verifyNoInteractions(system);
    }
    @Test void bootHashMismatchCannotBecomeActive() {
        var receipt = state("resource", HASH, "b".repeat(64), "loaded", true, false);
        assertFalse(LuaDeploymentService.matches(HASH, receipt));
        when(lua.status("device")).thenReturn(receipt);
        var d = deployment("verifying", HASH); releases.advance(d);
        verify(store).transition(d, "awaiting_restart", null, 15);
    }
    @Test void runtimeFailureIsVisibleAndDoesNotAutomaticallyRollbackOrReboot() {
        when(lua.status("device")).thenReturn(state("resource", HASH, HASH, "failed", false, false));
        var d = deployment("active", HASH); releases.advance(d);
        verify(store).transition(eq(d), eq("runtime_failed"), contains("业务配置已保留"), eq(0));
        verify(lua, never()).disable(anyString()); verifyNoInteractions(system);
    }
    @Test void explicitConfigurationChangesAreReportedWithoutOverwritingTheTerminal() {
        when(lua.status("device")).thenReturn(state("native", null, null, "native", false, false));
        var d = deployment("active", HASH); releases.advance(d);
        verify(store).transition(eq(d), eq("drifted"), anyString(), eq(0));
        verify(lua, never()).select(anyString(), anyString());
    }
    @Test void explicitTerminalRejectionRetainsItsReceiptAndNeverRequestsReboot() {
        when(lua.status("device")).thenReturn(state("native", null, null, "native", false, false));
        var snapshot = mock(DeviceResourceService.DeviceResourcesView.class);
        when(snapshot.snapshotValid()).thenReturn(true);
        when(snapshot.items()).thenReturn(java.util.List.of(new DeviceResourceService.ObservedResourceView(
                HASH, "lua_ui", 1024, true, "resource", "UI", null, java.util.List.of(), java.util.Map.of(), false)));
        when(devices.snapshot("device")).thenReturn(snapshot);
        var d = deployment("selecting", HASH);
        when(store.ownsLease(d)).thenReturn(true);
        var receipt = new LuaUiService.Receipt("select-rejected", false, false, "resource_limit", null, null, false);
        when(lua.select("device", HASH)).thenReturn(receipt);
        var error = assertThrows(IllegalStateException.class, () -> releases.advance(d));
        assertTrue(error.getMessage().contains("resource_limit"));
        verify(store).command(d, receipt);
        verify(store, never()).transition(eq(d), eq("verifying"), any(), anyInt());
        verifyNoInteractions(system);
    }

    @Test void nativeConfirmationRequiresCompletedBootAndNoPendingRestart() {
        assertTrue(LuaDeploymentService.matches(null, state("native", null, null, "native", false, false)));
        assertFalse(LuaDeploymentService.matches(null, state("native", null, null, "native", true, false)));
    }
    @Test void offlineDeploymentKeepsItsProgressAndNeverSendsCommands() {
        when(connections.isOnline("device")).thenReturn(false);
        var d = deployment("importing", HASH); releases.advance(d);
        verify(store).transition(d, "importing", "设备离线，等待重新上线", 15);
        verifyNoInteractions(lua, system, transfers);
    }
    @Test void noRestartIsQueuedWithoutExplicitConfirmation() {
        assertThrows(IllegalArgumentException.class, () -> releases.restart("device", "release", false));
        verify(devices).assertOwnedDevice("device"); verifyNoInteractions(system, store);
    }
}
