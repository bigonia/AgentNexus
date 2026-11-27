package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.sim.SimulatedLcd085Device;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class BusinessConfigProjectionTest {
    @Test
    void atomicReplacementKeepsOldDeploymentWhenRejectedAndRetiresItOnlyAfterAck() {
        var capabilities = mock(CapabilityRegistryV2.class);
        when(capabilities.schemaFor("device")).thenReturn(Optional.of(SimulatedLcd085Device.SCHEMA));
        var requests = mock(PlatformRequestService.class);
        when(requests.send(eq("device"), eq("business.scenes.replace"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()),
                        CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("invalid_config")),
                        CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var properties = new V2ProtocolProperties();
        var tokens = mock(InteractionTokenService.class);
        var service = new BusinessConfigService(capabilities, new BusinessConfigValidator(properties), tokens,
                requests, properties, mock(ApplicationEventPublisher.class), device -> List.of());
        var config = new BusinessConfig("device", 1, List.of(BusinessScene.empty("same-business-home")));
        service.applyPrepared("device", new BusinessConfigService.Prepared(config, List.of(), "old")).join();
        var replacement = new BusinessConfigService.Prepared(config, List.of(), "new");
        assertThat(service.applyPrepared("device", replacement, java.util.Set.of("old")).join().ok()).isFalse();
        assertThat(service.deploymentState("device", "old")).isPresent();
        assertThat(service.deploymentState("device", "new")).isEmpty();
        assertThat(service.applyPrepared("device", replacement, java.util.Set.of("old")).join().ok()).isTrue();
        assertThat(service.deploymentState("device", "old")).isEmpty();
        assertThat(service.deploymentState("device", "new")).isPresent();
        verify(tokens, never()).revokeAllOfDeployment(anyString());
    }

    @Test
    void usesOnlyDeclaredScenesRequestForInstallOrderAndRemovalAndKeepsStateOnRejection() {
        var capabilities = mock(CapabilityRegistryV2.class);
        when(capabilities.schemaFor("device")).thenReturn(Optional.of(SimulatedLcd085Device.SCHEMA));
        var requests = mock(PlatformRequestService.class);
        when(requests.send(eq("device"), eq("business.scenes.replace"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var properties = new V2ProtocolProperties();
        var service = new BusinessConfigService(capabilities, new BusinessConfigValidator(properties),
                mock(InteractionTokenService.class), requests, properties, mock(ApplicationEventPublisher.class),
                device -> List.of());
        var a = new BusinessConfig("device", 1, List.of(BusinessScene.empty("a")));
        var b = new BusinessConfig("device", 2, List.of(BusinessScene.empty("b")));
        assertThat(service.applyPrepared("device", new BusinessConfigService.Prepared(a, List.of(), "a")).join().ok()).isTrue();
        assertThat(service.applyPrepared("device", new BusinessConfigService.Prepared(b, List.of(), "b")).join().ok()).isTrue();
        assertThat(service.setInstanceOrder("device", "a", List.of("a", "b")).join().ok()).isTrue();
        assertThat(service.effectiveState("device").orElseThrow().instanceId()).isEqualTo("a");
        var deviceState = service.effectiveDeviceState("device").orElseThrow();
        assertThat(deviceState.primaryInstanceId()).isEqualTo("a");
        assertThat(deviceState.instanceCount()).isEqualTo(2);
        assertThat(deviceState.config().scenes()).extracting(BusinessScene::id).containsExactly("a", "b");
        assertThat(deviceState.confirmedByDevice()).isTrue();
        assertThat(deviceState.appliedAt()).isNotNull();
        when(requests.send(eq("device"), eq("business.scenes.replace"), any()))
                .thenReturn(CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("busy")));
        assertThat(service.uninstallInstance("device", "a").join().ok()).isFalse();
        assertThat(service.deploymentState("device", "a")).isPresent();
        var bodies = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(requests, times(4)).send(eq("device"), eq("business.scenes.replace"), bodies.capture());
        assertThat(((Map<?, ?>) bodies.getAllValues().get(1)).containsKey("instance_id")).isFalse();
        assertThat((List<?>) ((Map<?, ?>) bodies.getAllValues().get(1)).get("scenes")).hasSize(2);
        assertThat(deviceState.config().toWireBody()).isEqualTo(bodies.getAllValues().get(2));
        assertThat(service.effectiveDeviceState("device").orElseThrow()).isEqualTo(deviceState);
    }
    @Test
    void restoredDeviceConfigurationIncludesEveryDeploymentAndIsNotConfirmed() {
        var properties = new V2ProtocolProperties();
        ActiveBusinessSource source = device -> List.of(
                new ActiveBusinessSource.ActiveInstance("a", new BusinessConfig(device, 1,
                        List.of(BusinessScene.empty("a")))),
                new ActiveBusinessSource.ActiveInstance("b", new BusinessConfig(device, 2,
                        List.of(BusinessScene.empty("b")))));
        var service = new BusinessConfigService(mock(CapabilityRegistryV2.class),
                new BusinessConfigValidator(properties), mock(InteractionTokenService.class),
                mock(PlatformRequestService.class), properties, mock(ApplicationEventPublisher.class), source);

        var state = service.effectiveDeviceState("device").orElseThrow();
        assertThat(state.primaryInstanceId()).isEqualTo("b");
        assertThat(state.instanceCount()).isEqualTo(2);
        assertThat(state.config().scenes()).extracting(BusinessScene::id).containsExactly("b", "a");
        assertThat(state.confirmedByDevice()).isFalse();
        assertThat(state.appliedAt()).isNull();
    }

}
