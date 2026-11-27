package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.agent.AgentMcpService;
import com.zwbd.agentnexus.sdui.agent.AgentPageToolService;
import com.zwbd.agentnexus.sdui.agent.AgentToolTransport;
import com.zwbd.agentnexus.sdui.preview.LuaPreviewService;
import com.zwbd.agentnexus.sdui.preview.LuaPreviewStore;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/sdui/agent-authoring/lua")
@RequiredArgsConstructor
public class LuaPreviewController {
    private final AgentMcpService access;
    private final AgentPageToolService pages;
    private final AgentToolTransport transport;
    private final LuaPreviewService previews;
    private final LuaPreviewStore store;

    @ModelAttribute
    public void privateResponse(jakarta.servlet.http.HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");
    }

    private void authorize() {
        if (!access.access().authoring()) throw new IllegalArgumentException("当前Token未授权创作");
    }

    @PostMapping("/operations/{operation}")
    public ApiResponse<Map<String, Object>> execute(@PathVariable String operation, @RequestBody Map<String, Object> args) {
        return envelope(transport.http(operation, args, (name, input) -> {
            authorize();
            if (pages.authoringTools().stream().noneMatch(t -> name.equals(t.get("name")))) throw new IllegalArgumentException("未知Lua创作操作");
            return pages.execute(name, input);
        }));
    }

    @GetMapping("/previews/{id}")
    public ApiResponse<Map<String, Object>> get(@PathVariable String id) {
        return envelope(transport.http("preview_get", Map.of(), (name, input) -> { authorize(); return previews.get(id); }));
    }

    private ApiResponse<Map<String, Object>> envelope(ResponseEntity<Map<String, Object>> response) {
        var body = response.getBody();
        return response.getStatusCode().is2xxSuccessful() ? ApiResponse.ok(body)
                : ApiResponse.error(40900, String.valueOf(body.get("reason")), body);
    }

    @ExceptionHandler({IllegalArgumentException.class, IllegalStateException.class})
    public ApiResponse<Map<String, Object>> rejected(RuntimeException error) {
        var failure = AgentToolTransport.failure(error);
        return ApiResponse.error(40900, String.valueOf(failure.get("reason")), failure);
    }

    @GetMapping(value="/previews/{id}/images/{index}", produces=MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> image(@PathVariable String id, @PathVariable int index) {
        authorize();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(store.image(id, index));
    }

    @GetMapping("/previews/{id}/inputs")
    public ApiResponse<Object> inputs(@PathVariable String id) {
        authorize(); return ApiResponse.ok(store.get(id, "preview").path("inputs"));
    }

    @GetMapping(value="/previews/{id}/source", produces=MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<byte[]> source(@PathVariable String id) {
        authorize();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "attachment; filename=module.lua")
                .body(store.get(id, "preview").path("source").asText().getBytes(StandardCharsets.UTF_8));
    }
}
