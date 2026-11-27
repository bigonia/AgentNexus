package com.zwbd.agentnexus.sdui.orchestration.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BusinessDefinitionApplicationServiceTest {

    @Test
    void savePassesExpectedVersionToStore() {
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        BusinessDefinition definition = new BusinessDefinition("business-1", "Demo", "", null,
                List.of(), List.of(), false);
        when(store.save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("api"),
                org.mockito.ArgumentMatchers.eq(7)))
                .thenReturn(new BusinessDefinitionStore.Stored(definition, 8));
        BusinessDefinitionApplicationService service = new BusinessDefinitionApplicationService(store,
                mock(BusinessDeploymentStore.class));

        assertThat(service.save("business-1", 7, Map.of("name", "Demo")).revision()).isEqualTo(8);
        verify(store).save(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq("api"),
                org.mockito.ArgumentMatchers.eq(7));
    }

    @Test
    void saveRejectsNegativeExpectedVersionBeforeWriting() {
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        BusinessDefinitionApplicationService service = new BusinessDefinitionApplicationService(store,
                mock(BusinessDeploymentStore.class));

        assertThatThrownBy(() -> service.save("business-1", -1, Map.of("name", "Demo")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("expectedVersion");
        verifyNoInteractions(store);
    }

    @Test
    void listReturnsTypedSummaryWithExistingJsonFieldNames() throws Exception {
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        BusinessDefinition definition = new BusinessDefinition("business-1", "Demo", "", null,
                List.of(), List.of(), false);
        when(store.list()).thenReturn(List.of(new BusinessDefinitionStore.Stored(definition, 4)));
        BusinessDefinitionApplicationService service = new BusinessDefinitionApplicationService(store,
                mock(BusinessDeploymentStore.class));

        BusinessDefinitionApplicationService.Summary summary = service.list().get(0);
        com.fasterxml.jackson.databind.JsonNode json = new ObjectMapper().valueToTree(summary);

        assertThat(json.get("businessId").asText()).isEqualTo("business-1");
        assertThat(json.get("name").asText()).isEqualTo("Demo");
        assertThat(json.get("version").asInt()).isEqualTo(4);
        assertThat(json.get("uis").asInt()).isZero();
        assertThat(json.get("flows").isArray()).isTrue();
        assertThat(json.get("mirror").asBoolean()).isFalse();
    }

    @Test
    void findReturnsTypedDetailWithDefinitionProjection() {
        BusinessDefinitionStore store = mock(BusinessDefinitionStore.class);
        BusinessDefinition definition = new BusinessDefinition("business-1", "Demo", "", null,
                List.of(), List.of(), false);
        when(store.find("business-1")).thenReturn(Optional.of(new BusinessDefinitionStore.Stored(definition, 2)));
        BusinessDefinitionApplicationService service = new BusinessDefinitionApplicationService(store,
                mock(BusinessDeploymentStore.class));

        BusinessDefinitionApplicationService.Detail detail = service.find("business-1").orElseThrow();

        assertThat(detail.revision()).isEqualTo(2);
        assertThat(detail.definition()).containsEntry("id", "business-1")
                .containsEntry("name", "Demo").containsKey("flows");
    }
}
