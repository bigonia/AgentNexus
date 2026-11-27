package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import com.zwbd.agentnexus.sdui.orchestration.compile.CompilationService;
import com.zwbd.agentnexus.sdui.orchestration.contract.*;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class DeploymentPreparationTest {
    private final BusinessDefinitionStore definitions = mock(BusinessDefinitionStore.class);
    private final BusinessDeploymentStore deployments = mock(BusinessDeploymentStore.class);
    private final InteractionTokenPort tokens = mock(InteractionTokenPort.class);
    private final ConfigGate gate = mock(ConfigGate.class);
    private final DeviceOwnershipQuery ownership = mock(DeviceOwnershipQuery.class);
    private final BusinessMaterialService materials = mock(BusinessMaterialService.class);
    private final DeploymentFreezeService service = new DeploymentFreezeService(definitions, deployments, tokens, gate,
            new CompilationService(id -> Optional.empty()), ownership, materials);

    @BeforeEach
    void definition() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "alice");
        var definition = new BusinessDefinition("biz", "Demo", "", DeviceSlots.LOCAL_ONLY, List.of(), List.of(), false);
        when(definitions.find("biz")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 2)));
        when(materials.freeze(any())).thenAnswer(call -> call.getArgument(0));
        when(ownership.findOwnership("A")).thenReturn(Optional.of(new DeviceOwnershipQuery.DeviceOwnership("alice")));
    }

    @AfterEach
    void clear() { GlobalContext.clear(); }

    @Test
    void preparationCompilesPlansWithoutCreatingDeploymentOrCredentials() {
        var result = service.prepare("biz", "A", List.of(), 2);
        assertThat(result.rejection()).isNull();
        assertThat(result.plans()).containsKey("A");
        assertThat(result.revision()).isEqualTo(2);
        verify(deployments, never()).create(anyString(), anyMap(), any(), anyMap());
        verifyNoInteractions(tokens);
        verify(materials, never()).readinessError(anyMap(), any(), anyString());
    }

    @Test
    void formalFreezeRechecksMaterialReadinessAfterPreparation() {
        assertThat(service.prepare("biz", "A", List.of(), 2).rejection()).isNull();
        when(materials.readinessError(anyMap(), any(), eq("A"))).thenReturn("inventory changed");
        var result = service.freeze("biz", "A", List.of(), 2);
        assertThat(result).isInstanceOfSatisfying(FreezeOutcome.Rejected.class,
                rejected -> assertThat(rejected.details()).contains("A: inventory changed"));
        verify(deployments, never()).create(anyString(), anyMap(), any(), anyMap());
        verifyNoInteractions(tokens);
    }

    @Test
    void staleRevisionIsRejectedBeforePreparingMaterials() {
        var result = service.prepare("biz", "A", List.of(), 1);
        assertThat(result.rejection().code()).isEqualTo(FreezeOutcome.Codes.EDIT_CONFLICT);
        verifyNoInteractions(materials, tokens);
    }
}
