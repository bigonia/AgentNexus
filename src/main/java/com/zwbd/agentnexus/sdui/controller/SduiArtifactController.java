package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.artifact.ArtifactView;
import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService;
import com.zwbd.agentnexus.sdui.artifact.SduiArtifactService.ArtifactBlob;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;


/** HTTP adapter for artifact metadata and inline blob downloads. */
@RestController
@RequestMapping("/api/v1/sdui")
@RequiredArgsConstructor
public class SduiArtifactController {

    private final SduiArtifactService artifacts;

    @GetMapping("/artifacts/{artifactId}")
    public ApiResponse<ArtifactView> artifact(@PathVariable String artifactId) {
        return artifacts.findView(artifactId).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "artifact not found: " + artifactId));
    }

    @GetMapping("/artifacts/{artifactId}/blob")
    public ResponseEntity<byte[]> artifactBlob(@PathVariable String artifactId) {
        ArtifactBlob blob = artifacts.findBlob(artifactId).orElse(null);
        if (blob == null) {
            return ResponseEntity.notFound().build();
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(blob.mimeType()));
        headers.setContentDispositionFormData("inline", blob.fileName());
        headers.setContentLength(blob.content().length);
        return ResponseEntity.ok().headers(headers).body(blob.content());
    }

    @GetMapping("/devices/{deviceId}/artifacts/latest")
    public ApiResponse<ArtifactView> latestDeviceArtifact(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = SduiArtifactService.AUDIO_RECORDING) String type) {
        return artifacts.findLatestView(deviceId, type).map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "artifact not found"));
    }
}
