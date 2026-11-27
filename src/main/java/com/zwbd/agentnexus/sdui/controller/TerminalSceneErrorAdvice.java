package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.scene.TerminalSceneService;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Order(-10)
@RestControllerAdvice(assignableTypes = {TerminalSceneController.class, AgentMcpController.class})
public class TerminalSceneErrorAdvice {
    @ExceptionHandler(TerminalSceneService.SceneFailure.class)
    public ResponseEntity<?> failure(TerminalSceneService.SceneFailure e) {
        int status = switch (e.code) {
            case "device_not_found", "interaction_not_found", "scene_not_found" -> 404;
            case "timeout" -> 504;
            default -> 409;
        };
        return ResponseEntity.status(status).body(Map.of("ok", false, "error", e.code, "reason", e.getMessage()));
    }
}
