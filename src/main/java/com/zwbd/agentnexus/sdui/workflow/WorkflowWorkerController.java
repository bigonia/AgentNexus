package com.zwbd.agentnexus.sdui.workflow;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.function.Supplier;

@RestController
@RequestMapping("/api/v1/sdui/processing/worker")
@RequiredArgsConstructor
public class WorkflowWorkerController {
    private final WorkflowProcessingService service;
    public record Request(String credential,String instanceId,String taskId,String leaseToken,JsonNode output,String error) { }
    @PostMapping("/claim") public ResponseEntity<?> claim(@RequestBody Request request) {
        return respond(() -> service.claim(service.worker(request.credential()),request.instanceId()));
    }
    @PostMapping("/renew") public ResponseEntity<?> renew(@RequestBody Request request) {
        return respond(() -> service.renew(service.worker(request.credential()),request.taskId(),request.leaseToken()));
    }
    @PostMapping("/complete") public ResponseEntity<?> complete(@RequestBody Request request) {
        return respond(() -> {
            if((request.output()==null)==(request.error()==null)) throw new IllegalArgumentException("output和error必须且只能提供一个");
            return service.complete(service.worker(request.credential()),request.taskId(),request.leaseToken(),request.output(),request.error());
        });
    }
    private ResponseEntity<?> respond(Supplier<Object> action) {
        try {return ResponseEntity.ok(action.get());}
        catch(OperationFailure e) {return ResponseEntity.status(e.status).body(Map.of("ok",false,"error",e.code,"reason",e.getMessage()));}
        catch(IllegalArgumentException e) {return ResponseEntity.unprocessableEntity().body(Map.of("ok",false,"error","invalid_input","reason",e.getMessage()));}
    }
}
