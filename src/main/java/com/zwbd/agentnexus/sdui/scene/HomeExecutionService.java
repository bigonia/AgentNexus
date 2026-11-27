package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Small Hook receiver. All mutations use the existing per-device execution lane. */
@Service
@RequiredArgsConstructor
public class HomeExecutionService {
    public record Report(String sessionId, String turnId, long startedAt, String state, String text) { }
    private static final long TIMEOUT_MS = 300_000;
    private static final class Execution {
        final Report report;
        final String client;
        final long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        volatile long revision;
        volatile boolean finished;
        Execution(Report report, String client) { this.report = report; this.client = client; }
    }

    private final TerminalSceneService scenes;
    private final TerminalSceneRegistry registry;
    private final PrimaryViewPublisher views;
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenants;
    private final Map<String, Execution> executions = new ConcurrentHashMap<>();

    public Map<String, Object> report(String device, Report report) {
        if (report == null || !validId(report.sessionId()) || !validId(report.turnId())
                || report.startedAt() <= 0 || report.startedAt() > System.currentTimeMillis() + 60_000
                || !Set.of("started", "completed", "failed", "interrupted").contains(report.state() == null ? "" : report.state())
                || report.text() != null && (report.text().isBlank() || report.text().getBytes(StandardCharsets.UTF_8).length > 64))
            throw new IllegalArgumentException("需要 sessionId、turnId、startedAt（本轮开始的毫秒时间戳）及执行状态；text 为1～64字节");
        String client = TerminalSceneService.clientId();
        return scenes.presentation(device, () -> {
            Execution current = executions.get(device);
            if (report.state().equals("started")) {
                if (current != null && report.startedAt() <= current.report.startedAt()) return result(device, false, "stale_or_duplicate");
                var execution = new Execution(report, client);
                if (!home(device) || report.startedAt() < registry.foreground(device).enteredAt) return result(device, false, "home_not_foreground");
                show(device, "doing", report.text() == null ? "Thinking" : report.text());
                execution.revision = registry.viewRevision(device);
                executions.put(device, execution);
                return result(device, true, "started");
            }
            if (current == null || current.finished || !current.client.equals(client)
                    || !current.report.sessionId().equals(report.sessionId()) || !current.report.turnId().equals(report.turnId())
                    || current.report.startedAt() != report.startedAt()) return result(device, false, "stale_or_duplicate");
            // Leaving home or displaying a result invalidates this animation's ownership.
            if (!home(device) || current.revision != registry.viewRevision(device)) {
                current.finished = true;
                return result(device, false, "view_changed");
            }
            String state = report.state().equals("completed") ? "success" : "fail";
            String text = report.text() != null ? report.text() : switch (report.state()) {
                case "completed" -> "OK!";
                case "failed" -> "Failed";
                default -> "Interrupted";
            };
            show(device, state, text);
            current.finished = true;
            return result(device, true, report.state());
        });
    }

    private boolean home(String device) {
        var foreground = registry.foreground(device);
        return foreground != null && TerminalSceneRegistry.HOME.equals(foreground.scene)
                && views.currentSceneId(device).filter(TerminalSceneRegistry.HOME_RULE::equals).isPresent();
    }

    private void show(String device, String state, String text) {
        var result = views.deliver(device, Map.of("sectionType", "status_section", "fields", Map.of("state", state, "text", text)), TerminalSceneRegistry.HOME_RULE);
        if (!result.ok()) throw new TerminalSceneService.SceneFailure(result.error(), "首页状态下发失败");
    }

    private static boolean validId(String id) { return id != null && !id.isBlank() && id.length() <= 128; }
    private static Map<String, Object> result(String device, boolean displayed, String reason) {
        return Map.of("ok", true, "deviceId", device, "displayed", displayed, "reason", reason);
    }

    @Scheduled(fixedDelay = 1000)
    public void expire() {
        executions.forEach((device, execution) -> {
            if (execution.finished || execution.deadline > System.currentTimeMillis()) return;
            tasks.execute(device, "home.timeout", () -> tenants.runWith(device, () -> {
                if (executions.get(device) != execution || execution.finished) return;
                if (home(device) && execution.revision == registry.viewRevision(device)) show(device, "fail", "Timed out");
                execution.finished = true;
            }));
        });
    }

    @EventListener
    public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {
        // Keep the watermark until forget/new turn: a late retry must not replay a disconnected turn.
        tasks.execute(event.deviceId(), "home.disconnect", () -> {
            var execution = executions.get(event.deviceId());
            if (execution != null) execution.finished = true;
        });
    }

    @EventListener
    public void takeover(com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent event) {
        tasks.execute(event.deviceId(), "home.takeover", () -> {
            var execution = executions.get(event.deviceId());
            if (execution != null) execution.finished = true;
        });
    }

    @EventListener
    public void forgotten(com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent event) { executions.remove(event.deviceId()); }
}
