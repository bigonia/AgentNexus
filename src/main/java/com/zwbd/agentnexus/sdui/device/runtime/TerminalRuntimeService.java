package com.zwbd.agentnexus.sdui.device.runtime;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.DisplaySessionService;
import com.zwbd.agentnexus.sdui.v2.display.SectionViewResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class TerminalRuntimeService {
    public record Business(String deploymentId, String businessId, String businessName, long deploymentSerial) { }
    public record Configuration(String confirmation) { }
    public record View(String kind, String sceneId, String deploymentId, String sectionType,
                       boolean snapshotAvailable) { }
    public record Status(String deviceId, boolean online, Instant observedAt, Configuration configuration,
                         View view, List<Business> businesses) { }

    private final DeploymentManagementService deployments;
    private final BusinessConfigService configs;
    private final CapabilityManagementQuery capabilities;
    private final SectionViewResolver sections;
    private final DisplaySessionService displays;

    public Status status(String deviceId) {
        var order = deployments.deviceBusinessOrder(deviceId);
        List<Business> businesses = order.instanceOrder().stream().map(id -> {
            var deployment = deployments.status(id).orElseThrow(
                    () -> new IllegalStateException("业务部署已变化，请刷新状态"));
            return new Business(id, deployment.businessId(), deployment.businessName(), deployment.deploymentSerial());
        }).toList();
        var state = configs.effectiveDeviceState(deviceId);
        String confirmation = state.map(value -> value.confirmedByDevice() ? "confirmed" : "unconfirmed")
                .orElse(businesses.isEmpty() ? "none" : "unknown");
        var snapshot = sections.snapshot(deviceId);
        String sceneId = snapshot.map(value -> value.sceneId()).orElse(null);
        // Resolve the view from its scene; the latest flow ownership can describe another business.
        String deploymentId = sceneId == null ? null : configs.stateForScene(deviceId, sceneId)
                .map(value -> value.instanceId()).filter(id -> businesses.stream()
                        .anyMatch(business -> business.deploymentId().equals(id))).orElse(null);
        String kind = "none";
        boolean snapshotAvailable = false;
        String sectionType = null;
        if (displays.resourceImageSnapshot(deviceId).isPresent() || displays.imageSnapshot(deviceId).isPresent() || displays.modeOf(deviceId) == DisplaySessionService.ViewMode.IMAGE) {
            kind = "image";
        } else if (displays.canvasSnapshot(deviceId).isPresent()
                || displays.modeOf(deviceId) == DisplaySessionService.ViewMode.CANVAS) {
            kind = "canvas";
        } else if (snapshot.isPresent()) {
            kind = "section";
            snapshotAvailable = true;
            Object type = snapshot.get().section().get("sectionType");
            sectionType = type == null ? null : type.toString();
        }
        return new Status(deviceId, capabilities.online(deviceId), Instant.now(), new Configuration(confirmation),
                new View(kind, sceneId, deploymentId, sectionType, snapshotAvailable), businesses);
    }

    public Status setBusinessOrder(String deviceId, List<String> deploymentIds) {
        deployments.setDeviceBusinessOrder(deviceId, deploymentIds);
        return status(deviceId);
    }
}
