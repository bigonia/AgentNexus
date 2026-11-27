package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.artifact.ArtifactView;
import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService;
import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService.ArtifactBlob;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.Optional;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class SduiArtifactControllerTest {

    private SduiArtifactService artifactService;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        artifactService = mock(SduiArtifactService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new SduiArtifactController(artifactService)).build();
    }

    @Test
    void returnsArtifactMetadataAndBlob() throws Exception {
        when(artifactService.findView("art-1")).thenReturn(Optional.of(view()));
        when(artifactService.findBlob("art-1"))
                .thenReturn(Optional.of(new ArtifactBlob("audio/wav", "art-1", new byte[]{1, 2, 3})));

        mockMvc.perform(get("/api/v1/sdui/artifacts/art-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifactId").value("art-1"))
                .andExpect(jsonPath("$.data.artifactRef").value("artifact:art-1"))
                .andExpect(jsonPath("$.data.blobBytes").value(3))
                .andExpect(jsonPath("$.data.metadata.durationMs").value(100));
        mockMvc.perform(get("/api/v1/sdui/artifacts/art-1/blob"))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "audio/wav"))
                .andExpect(content().bytes(new byte[]{1, 2, 3}));
    }

    @Test
    void returnsLatestDeviceArtifact() throws Exception {
        when(artifactService.findLatestView("dev-1", SduiArtifactService.AUDIO_RECORDING))
                .thenReturn(Optional.of(view()));

        mockMvc.perform(get("/api/v1/sdui/devices/dev-1/artifacts/latest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.artifactId").value("art-1"));
    }

    private ArtifactView view() {
        return new ArtifactView("art-1", "artifact:art-1", "/api/v1/sdui/artifacts/art-1/blob",
                "dev-1", SduiArtifactService.AUDIO_RECORDING, "audio/wav", java.util.Map.of("durationMs", 100),
                "hello", 100, 22050, 3, "2026-06-23T09:00:00", "2026-06-23T16:00:00Z");
    }
}
