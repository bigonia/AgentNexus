package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessScene;
import com.zwbd.agentnexus.sdui.v2.business.ResponseStep;
import com.zwbd.agentnexus.sdui.v2.business.TriggerBinding;
import com.zwbd.agentnexus.sdui.v2.business.TriggerSource;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeploymentActiveBusinessSourceTest {

    @Test
    void restoresOnlySuccessfullyAppliedV2ConfigurationWithOriginalTokens() {
        BusinessDeploymentStore store = mock(BusinessDeploymentStore.class);
        BusinessConfig applied = new BusinessConfig("dev-1", 37L, List.of(
                new BusinessScene("scene-1", "flow-1", List.of(
                        new TriggerBinding("platform.trigger", TriggerSource.PLATFORM, "trigger-token",
                                List.of(new ResponseStep("platform.interaction.report",
                                        Map.of("token", "report-token"))), "biz:one:flow-1")))));
        BusinessDeploymentStore.Deployment active = deployment("active", "ok", applied.toPersisted());
        when(store.activeOfDevice("dev-1")).thenReturn(Optional.of(active));
        DeploymentActiveBusinessSource source = new DeploymentActiveBusinessSource(store);

        BusinessConfig restored = source.activeConfigOf("dev-1").orElseThrow();

        assertEquals(37L, restored.configVersion());
        assertEquals("flow-1", restored.scenes().get(0).name());
        assertEquals("trigger-token", restored.triggers().get(0).token());
        assertEquals("report-token", restored.triggers().get(0).responses().get(0).params().get("token"));
        assertEquals("biz:one:flow-1", restored.triggers().get(0).contextRef());
        assertEquals(applied.toWireBody(), restored.toWireBody());
    }

    @Test
    void doesNotRestoreOfflineOrStoppedDeployment() {
        BusinessDeploymentStore store = mock(BusinessDeploymentStore.class);
        when(store.activeOfDevice("dev-1")).thenReturn(Optional.of(deployment("active", "skipped", Map.of())));
        DeploymentActiveBusinessSource source = new DeploymentActiveBusinessSource(store);
        assertFalse(source.activeConfigOf("dev-1").isPresent());

        when(store.activeOfDevice("dev-1")).thenReturn(Optional.of(deployment("stopped", "ok", Map.of("scenes", List.of()))));
        assertTrue(source.activeConfigOf("dev-1").isEmpty());
    }

    @Test
    void restoresRulesWhenViewPushFailedAfterRulesWereApplied() {
        BusinessDeploymentStore store = mock(BusinessDeploymentStore.class);
        BusinessConfig applied = new BusinessConfig("dev-1", 4L,
                List.of(new BusinessScene("scene-1", List.of())));
        when(store.activeOfDevice("dev-1")).thenReturn(Optional.of(
                deployment("active", "failed", applied.toPersisted())));

        assertEquals(4L, new DeploymentActiveBusinessSource(store)
                .activeConfigOf("dev-1").orElseThrow().configVersion());
    }

    private static BusinessDeploymentStore.Deployment deployment(String status, String deviceStatus,
                                                                  Map<String, Object> appliedConfig) {
        return new BusinessDeploymentStore.Deployment("dep-1", "biz-1", 1, status,
                Map.of("local", "dev-1"), Map.of(),
                Map.of("dev-1", Map.of("status", deviceStatus, "appliedConfig", appliedConfig)), null, null);
    }
}
