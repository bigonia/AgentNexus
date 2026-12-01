package com.zwbd.agentnexus.sdui.scene;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.debug.PlatformRequestDispatcher;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import com.zwbd.agentnexus.sdui.v2.transport.RgbCommandControl;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Small Hook receiver. All mutations use the existing per-device execution lane. */
@Slf4j
@Service
@RequiredArgsConstructor
public class HomeExecutionService {
    public record Report(String sessionId, String turnId, long startedAt, String state, String text) { }
    private static final long TIMEOUT_MS = 300_000;
    /** Temporary display lifetime, aligned with other temporary pages; result pages return to the default page. */
    private static final long RESULT_HOLD_MS = 10_000;
    /** The result indicator blinks this long, then turns off. */
    private static final long LIGHT_HOLD_MS = 4_000;
    /** Watchdog: an indicator that outlives any plausible turn is turned off. */
    private static final long LIGHT_MAX_MS = 600_000;
    private static final String LIGHT_ACTION = "feedback.rgb.set";
    private static final String LIGHT_OFF = "feedback.rgb.off";
    // Terminal home palette (accent / success / fail) so the indicator matches the status page.
    private static final Map<String, Object> LIGHT_DOING = Map.of(
            "r", 142, "g", 200, "b", 255, "brightness", 40, "mode", "breathe");
    private static final Map<String, Object> LIGHT_SUCCESS = Map.of(
            "r", 135, "g", 221, "b", 179, "brightness", 40, "mode", "blink");
    private static final Map<String, Object> LIGHT_FAIL = Map.of(
            "r", 243, "g", 155, "b", 149, "brightness", 40, "mode", "blink");

    private static final class Execution {
        final Report report;
        final String client;
        final long deadline = System.currentTimeMillis() + TIMEOUT_MS;
        volatile long revision;
        volatile boolean finished;
        volatile String lightToken;
        volatile long lightLitAt;
        volatile long lightDue;
        volatile long resultDue;
        Execution(Report report, String client) { this.report = report; this.client = client; }
    }

    private final TerminalSceneService scenes;
    private final TerminalSceneRegistry registry;
    private final PrimaryViewPublisher views;
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenants;
    private final PlatformRequestDispatcher dispatcher;
    private final RgbCommandControl rgb;
    private final CapabilityQueryService capabilities;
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
                show(device, execution, "doing", report.text() == null ? "Thinking" : report.text());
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
                current.resultDue = 0;
                lightOff(device, current);
                return result(device, false, "view_changed");
            }
            String state = report.state().equals("completed") ? "success" : "fail";
            String text = report.text() != null ? report.text() : switch (report.state()) {
                case "completed" -> "OK!";
                case "failed" -> "Failed";
                default -> "Interrupted";
            };
            show(device, current, state, text);
            current.revision = registry.viewRevision(device);
            current.finished = true;
            return result(device, true, report.state());
        });
    }

    private boolean home(String device) {
        var foreground = registry.foreground(device);
        return foreground != null && TerminalSceneRegistry.HOME.equals(foreground.scene)
                && views.currentSceneId(device).filter(TerminalSceneRegistry.HOME_RULE::equals).isPresent()
                && views.currentPageId(device).filter("home"::equals).isPresent();
    }

    private void show(String device, Execution execution, String state, String text) {
        var result = views.deliver(device, Map.of("sectionType", "status_section", "fields", Map.of("state", state, "text", text)), TerminalSceneRegistry.HOME_RULE);
        if (!result.ok()) throw new TerminalSceneService.SceneFailure(result.error(), "首页状态下发失败");
        // Thinking holds until released; a result is a temporary display and returns to the default page.
        execution.resultDue = "doing".equals(state) ? 0 : System.currentTimeMillis() + RESULT_HOLD_MS;
        light(device, execution, state);
    }

    /** Screen and indicator stay in one palette; the light is best effort and never fails the report. */
    private void light(String device, Execution execution, String state) {
        boolean supported = capabilities.actions(device).stream()
                .anyMatch(action -> LIGHT_ACTION.equals(action.name()) && action.usableInRequest());
        if (!supported) return;
        Map<String, Object> body = switch (state) {
            case "doing" -> LIGHT_DOING;
            case "success" -> LIGHT_SUCCESS;
            default -> LIGHT_FAIL;
        };
        try {
            var captured = rgb.capture(() -> dispatcher.ordinaryOperation(() -> dispatcher.dispatch(device, LIGHT_ACTION, body)));
            if (!captured.result().ok()) {
                log.info("首页状态灯未确认: device={}, state={}, error={}", device, state, captured.result().error());
                return;
            }
            execution.lightToken = captured.token();
            execution.lightLitAt = System.currentTimeMillis();
            execution.lightDue = "doing".equals(state) ? 0 : execution.lightLitAt + LIGHT_HOLD_MS;
            log.info("首页状态灯已下发: device={}, state={}", device, state);
        } catch (RuntimeException error) {
            log.info("首页状态灯下发失败: device={}, state={}, error={}", device, state, error.getMessage());
        }
    }

    /** Guarded by the light token so a newer indicator is never cleared by an older turn. */
    private void lightOff(String device, Execution execution) {
        String token = execution.lightToken;
        execution.lightToken = null;
        execution.lightDue = 0;
        execution.lightLitAt = 0;
        if (token == null) return;
        try {
            var result = rgb.ifCurrent(device, token,
                    () -> dispatcher.ordinaryOperation(() -> dispatcher.dispatch(device, LIGHT_OFF, Map.of())),
                    () -> null);
            if (result != null && result.ok()) log.info("首页状态灯已关闭: device={}", device);
        } catch (RuntimeException error) {
            log.info("首页状态灯关闭失败: device={}, error={}", device, error.getMessage());
        }
    }

    private static boolean validId(String id) { return id != null && !id.isBlank() && id.length() <= 128; }
    private static Map<String, Object> result(String device, boolean displayed, String reason) {
        return Map.of("ok", true, "deviceId", device, "displayed", displayed, "reason", reason);
    }

    @Scheduled(fixedDelay = 1000)
    public void expire() {
        long now = System.currentTimeMillis();
        executions.forEach((device, execution) -> {
            if (!execution.finished && execution.deadline <= now) {
                tasks.execute(device, "home.timeout", () -> tenants.runWith(device, () -> {
                    if (executions.get(device) != execution || execution.finished) return;
                    if (home(device) && execution.revision == registry.viewRevision(device)) {
                        show(device, execution, "fail", "Timed out");
                        execution.revision = registry.viewRevision(device);
                    }
                    execution.finished = true;
                }));
            }
            if (execution.resultDue > 0 && execution.resultDue <= now) {
                tasks.execute(device, "home.result.return", () -> tenants.runWith(device, () -> {
                    if (executions.get(device) != execution || execution.resultDue <= 0) return;
                    if (!home(device) || execution.revision != registry.viewRevision(device)) {
                        execution.resultDue = 0;
                        return;
                    }
                    execution.resultDue = 0;
                    execution.finished = true;
                    scenes.restorePrimary(device);
                    log.info("首页结果页到期回到默认页: device={}", device);
                }));
            }
            if (execution.lightToken != null && (execution.lightDue > 0 && execution.lightDue <= now
                    || execution.lightLitAt > 0 && execution.lightLitAt + LIGHT_MAX_MS <= now)) {
                tasks.execute(device, "home.light.off", () -> tenants.runWith(device, () -> {
                    if (executions.get(device) != execution) return;
                    lightOff(device, execution);
                }));
            } else if (execution.lightToken != null && !execution.finished && execution.lightDue == 0) {
                // The indicator belongs to the foreground home; leaving it (apps, selection, debug) clears it.
                tasks.execute(device, "home.light.leave", () -> tenants.runWith(device, () -> {
                    if (executions.get(device) != execution || execution.finished || execution.lightDue > 0) return;
                    if (home(device)) return;
                    execution.lightDue = System.currentTimeMillis();
                    lightOff(device, execution);
                }));
            }
        });
    }

    @EventListener
    public void disconnected(com.zwbd.agentnexus.sdui.v2.session.DeviceDisconnectedEvent event) {
        // Keep the watermark until forget/new turn: a late retry must not replay a disconnected turn.
        tasks.execute(event.deviceId(), "home.disconnect", () -> {
            var execution = executions.get(event.deviceId());
            if (execution != null) {
                execution.finished = true;
                execution.lightToken = null;
                execution.lightDue = 0;
                execution.lightLitAt = 0;
            }
        });
    }

    /**
     * The terminal keeps its local light animation across a reconnect or a platform restart,
     * so switching back to home must also stop whatever indicator an earlier turn left running.
     */
    @EventListener
    public void ready(DeviceRuntimeReadyEvent event) {
        String device = event.deviceId();
        tasks.execute(device, "home.light.reset", () -> tenants.runWith(device, () -> {
            var execution = executions.get(device);
            if (execution != null && execution.lightToken != null) return;
            if (!home(device)) return;
            try {
                dispatcher.ordinaryOperation(() -> dispatcher.dispatch(device, LIGHT_OFF, Map.of()));
                log.info("首页状态灯已关闭（重连补齐）: device={}", device);
            } catch (RuntimeException error) {
                log.info("首页状态灯关闭失败（重连补齐）: device={}, error={}", device, error.getMessage());
            }
        }));
    }

    @EventListener
    public void takeover(com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent event) {
        tasks.execute(event.deviceId(), "home.takeover", () -> {
            var execution = executions.get(event.deviceId());
            if (execution != null) {
                execution.finished = true;
                lightOff(event.deviceId(), execution);
            }
        });
    }

    @EventListener
    public void forgotten(com.zwbd.agentnexus.sdui.device.contract.DeviceForgottenEvent event) { executions.remove(event.deviceId()); }
}
