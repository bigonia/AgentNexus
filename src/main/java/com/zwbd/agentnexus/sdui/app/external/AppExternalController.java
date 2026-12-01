package com.zwbd.agentnexus.sdui.app.external;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Every external request is authenticated with an installation-scoped credential. */
@RestController
@RequestMapping("/api/v1/sdui/apps/{id}")
@RequiredArgsConstructor
public class AppExternalController {
    private final AppExternalService external;
    public record Invocation(String credential, String requestId, Integer expectedRevision, JsonNode input) { }
    public record Credential(String credential) { }
    public record Upload(String credential, String base64) { }

    @PostMapping("/entries/{entry}/invoke")
    public ResponseEntity<?> invoke(@PathVariable String id, @PathVariable String entry, @RequestBody Invocation request) {
        return ResponseEntity.accepted().body(external.invoke(id, entry, request.credential(), request.requestId(), request.expectedRevision(), request.input()));
    }

    @PostMapping("/runs/{runId}/query")
    public Object query(@PathVariable String id, @PathVariable String runId, @RequestBody Credential request) {
        return external.query(id, runId, request.credential());
    }

    @PostMapping("/artifacts/upload")
    public Object upload(@PathVariable String id, @RequestBody Upload request) {
        return external.upload(id, request.credential(), request.base64());
    }

    @PostMapping("/artifacts/{artifactId}/content")
    public ResponseEntity<byte[]> content(@PathVariable String id, @PathVariable String artifactId, @RequestBody Credential request) {
        return ResponseEntity.ok().header("Content-Type", "application/octet-stream")
                .header("Cache-Control", "no-store").body(external.content(id, artifactId, request.credential()));
    }

    @ExceptionHandler(OperationFailure.class)
    public ResponseEntity<?> failure(OperationFailure error) {
        return ResponseEntity.status(error.status).body(Map.of("ok", false, "error", error.code, "reason", error.getMessage()));
    }
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<?> invalid(IllegalArgumentException error) {
        return ResponseEntity.badRequest().body(Map.of("ok", false, "error", "invalid_input", "reason", error.getMessage()));
    }
}
