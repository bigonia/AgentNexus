package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.model.*;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.orchestration.plan.PlanStep;
import com.zwbd.agentnexus.sdui.orchestration.runtime.InvocationScope;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.*;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.v2.capability.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BusinessMaterialServiceTest {
    private final SduiResourceRepository resources = mock(SduiResourceRepository.class);
    private final DeviceResourceService devices = mock(DeviceResourceService.class);
    private final CapabilityRegistryV2 capabilities = mock(CapabilityRegistryV2.class);
    private final LightSequenceResourceService lightSequences = mock(LightSequenceResourceService.class);
    private final BusinessMaterialService service = new BusinessMaterialService(resources, devices, capabilities,
            mock(BusinessDeploymentStore.class), lightSequences);

    {
        when(lightSequences.materialize(any())).thenAnswer(call -> call.getArgument(0));
    }
    private final String hash = "a".repeat(64);

    @Test
    void freezeUsesCatalogFactsAndKeepsMetadataStableAcrossEditsAndCodecRoundTrip() {
        var resource = new SduiResourceEntity();
        resource.setId("music"); resource.setType("pcm_s16le"); resource.setSha256(hash);
        resource.setSize(44164); resource.setTitle("原始标题");
        when(resources.findById("music")).thenReturn(Optional.of(resource));
        when(resources.findByIdForUpdate("music")).thenReturn(Optional.of(resource));
        var input = new ValueArgument.Catalog("music", null, Map.of("sha256", "forged"));
        var title = new ValueArgument.Catalog("music", "title", Map.of("title", "forged"));
        var play = new FlowStep(DeviceRole.LOCAL, "audio.play", Map.of("source", input), Map.of(), null, Map.of());
        var show = new FlowStep(DeviceRole.LOCAL, "ui.show", Map.of(), Map.of(), "home", Map.of("text", title));
        var definition = new BusinessDefinition("business", "名称", "", null, List.of(),
                List.of(new Flow("start", FlowEntry.initialization(), List.of(play, show))), false);
        var frozen = service.freeze(definition);
        resource.setTitle("修改后的标题");
        var restored = BusinessDefinitionCodec.fromMap(BusinessDefinitionCodec.toMap(frozen));
        var frozenInput = (ValueArgument.Catalog) restored.flows().get(0).steps().get(0).with().get("source");
        assertThat(frozenInput.frozen().get("sha256")).isEqualTo(hash);
        assertThat(new InvocationScope().resolve(restored.flows().get(0).steps().get(1).bind().get("text")))
                .isEqualTo("原始标题");
        assertThat(input.frozen().get("sha256")).isEqualTo("forged");
    }

    @Test
    void rejectsWrongTypeAndMissingCatalogEntry() {
        var resource = new SduiResourceEntity(); resource.setType("indexed_image");
        when(resources.findById("image")).thenReturn(Optional.of(resource));
        assertThatThrownBy(() -> service.resolve(new ValueArgument.Catalog("image", null, Map.of()), "pcm_s16le", false))
                .hasMessageContaining("类型不匹配");
        assertThatThrownBy(() -> service.resolve(new ValueArgument.Catalog("deleted", null, Map.of()), "pcm_s16le", false))
                .hasMessageContaining("不存在");
    }

    @Test
    void checksRemoteConsumerAndRejectsInvalidatedInventory() {
        var input = new ValueArgument.Catalog("music", null,
                Map.of("sha256", hash, "type", "pcm_s16le", "size", 44164, "title", "音乐"));
        var step = new FlowStep(DeviceRole.TARGET, "audio.play", Map.of("source", input), Map.of(), null, Map.of());
        var definition = new BusinessDefinition("b", "名称", "", null, List.of(),
                List.of(new Flow("play", FlowEntry.initialization(), List.of(step))), false);
        var plan = new FrozenScenePlan(TriggerCatalog.compile(definition).catalog(), List.of(),
                List.of(PlanStep.platform(step, "play", 0, "")), List.of());
        var plans = Map.of("A", plan);
        var bindings = new DeviceBindings("A", List.of("B"));
        when(capabilities.schemaFor("B")).thenReturn(Optional.of(new CapabilitySchemaV2("3", "1", "board", List.of(),
                List.of(new CapabilitySchemaV2.ActionSpec("audio.resource.play", List.of(), List.of("request")),
                        new CapabilitySchemaV2.ActionSpec("audio.resource.stop", List.of(), List.of("request"))),
                null, List.of("audio.resource.state"))));
        when(devices.snapshot("B")).thenReturn(new DeviceResourceService.DeviceResourcesView("B", true, true, "ready",
                100000L, 50000L, Map.of(), 1L, null, true, null, false, "connection_changed", 1, List.of()));
        assertThat(service.readinessError(plans, bindings, "A")).isNull();
        assertThat(service.readinessError(plans, bindings, "B")).contains("第 1 步", "清单尚未确认");
        verify(devices, never()).snapshot("A");
    }
    @Test
    void preparationAndReadinessShareMirroredRemoteConsumerRouting() {
        var input = new ValueArgument.Catalog("music", null, Map.of());
        var step = new FlowStep(DeviceRole.TARGET, "audio.play", Map.of("source", input), Map.of(), null, Map.of());
        var definition = new BusinessDefinition("b", "Demo", "", null, List.of(),
                List.of(new Flow("play", FlowEntry.initialization(), List.of(step))), false);
        var plan = new FrozenScenePlan(TriggerCatalog.compile(definition).catalog(), List.of(),
                List.of(PlanStep.platform(step, "play", 0, "")), List.of());
        var dependencies = service.dependencies(Map.of("A", plan, "B", plan), new DeviceBindings("A", List.of("B", "C")));
        assertThat(dependencies).extracting(BusinessMaterialService.Dependency::deviceId).containsExactlyInAnyOrder("A", "B", "C");
        assertThat(dependencies).allSatisfy(item -> {
            assertThat(item.parameter()).isEqualTo("source");
            assertThat(item.flowKey()).isEqualTo("play");
        });
    }

}
