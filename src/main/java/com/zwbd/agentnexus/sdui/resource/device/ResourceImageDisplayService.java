package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import com.zwbd.agentnexus.sdui.v2.resource.SdCommandService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceSender;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Scene-aware local images, including replay when a business view is restored. */
@Service
@RequiredArgsConstructor
public class ResourceImageDisplayService {
    private com.zwbd.agentnexus.sdui.v2.display.LocalPageService localPages;
    @org.springframework.beans.factory.annotation.Autowired
    public void setLocalPages(com.zwbd.agentnexus.sdui.v2.display.LocalPageService pages) { this.localPages = pages; }
    private final DeviceResourceService resources;
    private final SdCommandService commands;
    private final TerminalSceneRegistry scenes;
    private final DisplaySessionService displays;
    private final DeviceSender sender;
    private final com.zwbd.agentnexus.sdui.v2.display.NetworkImageService networkImages;
    private final DeviceConnectionRegistry connections;
    private final com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver sections;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenant;

    public CompletableFuture<PlatformRequestService.Outcome> show(String deviceId,
            DisplaySessionService.ResourceImageSnapshot image, String sceneId) {
        if (!scenes.allowsView(deviceId, sceneId)) return failed("scene_busy");
        long generation = connections.currentGeneration(deviceId);
        var snapshot = resources.snapshot(deviceId);
        if (!snapshot.snapshotValid() || snapshot.items().stream().noneMatch(item -> image.sha256().equals(item.sha256())
                && com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(item.type()) && image.size() == item.size() && !item.metadataMismatch())) {
            return failed("设备图片素材不可用，请刷新设备资源并确认已同步");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sha256", image.sha256());
        if (sceneId != null && !sceneId.isBlank()) body.put("scene_id", sceneId);
        Map<String, Object> caller = localPages == null ? null : localPages.currentExpected(deviceId);
        long sentSequence = caller == null ? -1 : ((Number) caller.get("front_seq")).longValue();
        sender.pauseCanvasForClose(deviceId);
        try {
            return commands.execute(deviceId, V2Names.DISPLAY_RESOURCE_SHOW, body,
                    V2Names.DISPLAY_RESOURCE_STATE_EVENT, image.sha256(), 10_000, generation).handle((result, error) -> {
                if (error == null && connections.isCurrent(deviceId, generation) && result.completed() && "displayed".equals(result.event().path("state").asText())
                        && result.requestId().equals(result.event().path("origin_request_id").asText())
                        && "sd_resource".equals(result.event().path("source").asText())) {
                    synchronized (displays.snapshot(deviceId)) {
                        networkImages.invalidate(deviceId);
                        displays.rememberResourceImage(deviceId, image);
                        displays.rememberScene(deviceId, sceneId);
                        tenant.runWith(deviceId, () -> sections.forget(deviceId));
                        sender.clearCanvasState(deviceId);
                        scenes.viewAccepted(deviceId, sceneId);
                    }
                    if (localPages != null) localPages.renderedContext(caller, sentSequence);
                    return PlatformRequestService.Outcome.success();
                }
                sender.resumeCanvasAfterFailedClose(deviceId);
                return PlatformRequestService.Outcome.failure(error != null ? "素材显示状态未确认"
                        : result.error() != null ? result.error() : result.event() == null ? "素材显示状态未确认"
                        : result.event().path("error").asText("素材显示失败"));
            });
        } catch (RuntimeException error) {
            sender.resumeCanvasAfterFailedClose(deviceId);
            throw error;
        }
    }

    private static CompletableFuture<PlatformRequestService.Outcome> failed(String reason) {
        return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure(reason));
    }
}
