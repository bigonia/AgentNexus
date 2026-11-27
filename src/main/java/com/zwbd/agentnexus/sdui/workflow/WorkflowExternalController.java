package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Each request is authenticated by the scoped credential in its body; no Agent management token is needed. */
@RestController
@RequestMapping("/api/v1/sdui/apps")
@RequiredArgsConstructor
public class WorkflowExternalController {
    private final WorkflowExternalService external;
    public record Invocation(String credential,String requestId,Integer expectedRevision,JsonNode input) { }
    public record Query(String credential) { }

    @PostMapping("/{id}/operations/{operation}/invoke")
    public ResponseEntity<?> invoke(@PathVariable String id,@PathVariable String operation,@RequestBody Invocation request) {
        try {return ResponseEntity.accepted().body(external.invoke(id,operation,request.credential(),request.requestId(),request.expectedRevision(),request.input()));}
        catch(OperationFailure e) {return failure(e);}
        catch(IllegalArgumentException e) {return ResponseEntity.unprocessableEntity().body(Map.of("ok",false,"error","invalid_input","reason",e.getMessage()));}
    }

    @PostMapping("/{id}/runs/{runId}/query")
    public ResponseEntity<?> query(@PathVariable String id,@PathVariable String runId,@RequestBody Query request) {
        try {return ResponseEntity.ok(external.query(id,runId,request.credential()));}
        catch(OperationFailure e) {return failure(e);}
    }

    private ResponseEntity<?> failure(OperationFailure e) {
        return ResponseEntity.status(e.status).body(Map.of("ok",false,"error",e.code,"reason",e.getMessage()));
    }
}
