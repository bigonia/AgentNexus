package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProviderRegistryTest {

    @Test
    void emitsTypedProviderOverviewWithActionNamesAndNullableImplementation() {
        ObjectProvider<TtsProvider> tts = mock(ObjectProvider.class);
        ObjectProvider<SttProvider> stt = mock(ObjectProvider.class);
        when(tts.getIfAvailable()).thenReturn(null);
        when(stt.getIfAvailable()).thenReturn(null);
        ProviderRegistry registry = new ProviderRegistry(tts, stt);

        JsonNode json = new ObjectMapper().valueToTree(registry.overview());

        assertThat(json.get(PlatformActionContracts.AI_TTS).get("available").asBoolean()).isFalse();
        assertThat(json.get(PlatformActionContracts.AI_TTS).has("implementation")).isTrue();
        assertThat(json.get(PlatformActionContracts.AI_TTS).get("implementation").isNull()).isTrue();
        assertThat(json.get(PlatformActionContracts.AI_STT).get("available").asBoolean()).isFalse();
    }
}
