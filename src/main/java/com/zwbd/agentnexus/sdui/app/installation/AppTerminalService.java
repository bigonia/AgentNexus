package com.zwbd.agentnexus.sdui.app.installation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.app.definition.AppDefinitionStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRuntimeService;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.display.LocalPageService;
import com.zwbd.agentnexus.sdui.v2.transport.DeviceTaskExecutor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.*;

/** Terminal lifecycle and event routing for the unified app model. */
@Service
@RequiredArgsConstructor
public class AppTerminalService {
    private final AppInstallationStore installations;
    private final AppDefinitionStore definitions;
    private final AppTerminalCompiler compiler;
    private final BusinessConfigService configs;
    private final LocalPageService pages;
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenants;
    private final AppRuntimeService runtime;
    private final AppInstallationPreflight preflight;
    private final ObjectMapper mapper;
    private final com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher views;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneStore navigation;

    public List<com.zwbd.agentnexus.sdui.scene.TerminalSceneService.Scene> scenes(String device) {
        return ordered(device).stream().map(app -> {
            var installation = installations.get(GlobalContext.getUserId(), app.id());
            String name = definitions.get(installation.appId(), installation.revision()).definition().path("name").asText();
            return new com.zwbd.agentnexus.sdui.scene.TerminalSceneService.Scene(app.id(), "app", name);
        }).toList();
    }

    private List<AppInstallationStore.TerminalInstallation> ordered(String device) {
        var apps = new ArrayList<>(installations.activeForDevice(GlobalContext.getUserId(), device));
        List<String> order = navigation.settings(device).order();
        apps.sort(Comparator.comparingInt(app -> { int index = order.indexOf(app.id()); return index < 0 ? Integer.MAX_VALUE : index; }));
        return apps;
    }

    public String home(String device) {
        String home = navigation.home(device);
        return home != null && ordered(device).stream().anyMatch(app -> app.id().equals(home)
                && app.projection().path("config").has("initial_page_id")) ? home : null;
    }

    public boolean bound(String device, String id) { return ordered(device).stream().anyMatch(app -> app.id().equals(id)); }

    public void restore(String device, String installationId) {
        var snapshot = ordered(device).stream().filter(app -> app.id().equals(installationId)).findFirst()
                .orElseThrow(() -> new OperationFailure("not_found", 404, "此设备未安装该业务", null));
        String page = snapshot.projection().path("config").path("initial_page_id").asText();
        if (page.isEmpty()) { showApps(device, 0); return; }
        var result = pages.show(device, page).join();
        if (!result.ok()) throw new OperationFailure("home_failed", 409, result.error(), null);
    }

    public void showApps(String device, int offset) {
        if (offset < 0) throw new IllegalArgumentException("应用偏移无效");
        var apps = ordered(device);
        if (offset > apps.size()) throw new IllegalArgumentException("应用偏移超出范围");
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = offset; i < Math.min(offset + 3, apps.size()); i++) {
            var installation = installations.get(GlobalContext.getUserId(), apps.get(i).id());
            String name = definitions.get(installation.appId(), installation.revision()).definition().path("name").asText();
            items.add(Map.of("label", truncate(name, 48), "token", "app_open_" + installation.id()));
        }
        if (offset > 0) items.add(Map.of("label", "上一页", "token", "app_list_" + Math.max(0, offset - 3)));
        if (offset + 3 < apps.size()) items.add(Map.of("label", "下一页", "token", "app_list_" + (offset + 3)));
        Map<String, Object> section = items.isEmpty() ? Map.of("type", "text_section", "title", "应用", "text", "暂无已安装应用")
                : Map.of("type", "menu_section", "title", "应用", "items", items);
        var result = views.deliver(device, section, null);
        if (!result.ok()) throw new OperationFailure("launcher_failed", 409, result.error(), null);
    }

    private String truncate(String text, int limit) {
        StringBuilder result = new StringBuilder();
        for (int point : text.codePoints().toArray()) {
            String next = new String(Character.toChars(point));
            if ((result.toString() + next).getBytes(java.nio.charset.StandardCharsets.UTF_8).length > limit) break;
            result.append(next);
        }
        return result.toString();
    }

    public void install(AppInstallationStore.Installation installation) {
        String owner = GlobalContext.getUserId();
        JsonNode definition = definitions.get(installation.appId(), installation.revision()).definition();
        for (var binding : installations.roleBindings(installation).entrySet()) {
            String device = binding.getValue();
            var state = installations.devices(installation.id()).stream().filter(d -> d.deviceId().equals(device)).findFirst().orElseThrow();
            if ("failed".equals(state.status())) { retireProjection(owner, installation.id(), device); continue; }
            try {
                preflight.prepare(device, binding.getKey(), definition, () -> {
                    var current = installations.get(owner, installation.id());
                    if (!current.enabled() || !"installed".equals(current.status())) throw new OperationFailure("installation_inactive", 409, "安装已停用", null);
                });
            } catch (RuntimeException failure) {
                retireProjection(owner, installation.id(), device);
                installations.deviceResult(installation.id(), device, false, Objects.toString(failure.getMessage(), "preflight_failed"));
                continue;
            }
            tasks.submit(device, "app:install", () -> tenants.callWith(device, () -> {
                try {
                    if (!owner.equals(GlobalContext.getUserId())) throw new OperationFailure("device_not_owned", 403, "设备归属已变化", null);
                    var current = installations.get(owner, installation.id());
                    if (!current.enabled() || !"installed".equals(current.status()))
                        throw new OperationFailure("installation_inactive", 409, "安装已停用", null);
                    JsonNode snapshot = installations.projection(installation.id(), device);
                    BusinessConfig config;
                    if (snapshot.has("config")) {
                        config = BusinessConfig.fromPersisted(device, mapper.convertValue(snapshot.path("config"), Map.class));
                    } else {
                        var projection = compiler.compile(installation.id(), device, binding.getKey(), definition);
                        var frozen = mapper.createObjectNode();
                        frozen.set("config", mapper.valueToTree(projection.config().toPersisted()));
                        frozen.set("routes", mapper.valueToTree(projection.routes()));
                        installations.saveProjection(installation.id(), device, frozen);
                        config = projection.config();
                    }
                    installations.allowRestore(installation.id(), device, true);
                    var result = configs.applyPrepared(device, new BusinessConfigService.Prepared(config, List.of(), installation.id())).join();
                    if (!result.ok() && result.error() != null && (result.error().startsWith("projection_invalid")
                            || Set.of("config_invalid", "resource_exhausted", "unsupported_business_scenes_replace").contains(result.error()))) {
                        installations.allowRestore(installation.id(), device, false);
                        configs.deactivateForUninstall(device, installation.id());
                    }
                    installations.deviceResult(installation.id(), device, result.ok(), result.error());
                } catch (RuntimeException e) {
                    installations.deviceResult(installation.id(), device, false, Objects.toString(e.getMessage(), "terminal_install_failed"));
                }
                return null;
            })).join();
        }
    }

    private void retireProjection(String owner, String installationId, String device) {
        installations.allowRestore(installationId, device, false);
        if (owner.equals(tenants.ownerOf(device))) {
            try { tasks.submit(device, "app:preflight-cleanup", () -> tenants.callWith(device,
                    () -> configs.uninstallInstance(device, installationId).join())).join(); }
            catch (RuntimeException ignored) { /* Recovery always replaces the pack with eligible snapshots. */ }
        }
        configs.deactivateForUninstall(device, installationId);
    }

    public void remove(AppInstallationStore.Installation installation) {
        String owner = GlobalContext.getUserId();
        List<String> failures = new ArrayList<>();
        for (String device : installations.roleBindings(installation).values()) {
            try {
                tasks.submit(device, "app:remove", () -> tenants.callWith(device, () -> {
                    if (!owner.equals(GlobalContext.getUserId())) throw new OperationFailure("device_not_owned", 403, "设备归属已变化", null);
                    var result = configs.uninstallInstance(device, installation.id()).join();
                    if (!result.ok()) {
                        configs.deactivateForUninstall(device, installation.id());
                        installations.deviceResult(installation.id(), device, false, result.error());
                        throw new OperationFailure("terminal_remove_failed", 409, result.error(), null);
                    }
                    installations.deviceResult(installation.id(), device, false, "inactive");
                    return null;
                })).join();
            } catch (RuntimeException error) {
                configs.deactivateForUninstall(device, installation.id());
                installations.deviceResult(installation.id(), device, false, Objects.toString(error.getMessage(), "remove_failed"));
                failures.add(device);
            }
        }
        if (!failures.isEmpty()) throw new OperationFailure("terminal_remove_failed", 409,
                "平台已停用，以下设备尚未确认清理，重连后重试：" + failures, null);
    }

    public Map<String, Object> openForDevice(String device, String id) {
        if (!bound(device, id)) throw new OperationFailure("not_found", 404, "此设备未安装该业务", null);
        return open(installations.get(GlobalContext.getUserId(), id));
    }

    public Map<String, Object> open(AppInstallationStore.Installation installation) {
        if (!installation.enabled() || !"installed".equals(installation.status()))
            throw new OperationFailure("installation_inactive", 409, "安装未启用", null);
        JsonNode definition = definitions.get(installation.appId(), installation.revision()).definition();
        var entries = definition.path("entries").fields();
        while (entries.hasNext()) {
            var entry = entries.next();
            if (entry.getValue().path("type").asText().equals("open"))
                return runtime.entry(installation.id(), entry.getKey(), mapper.createObjectNode(), 0, null, null);
        }
        throw new OperationFailure("no_open_entry", 409, "业务未声明 open 入口", null);
    }

    public boolean handleReport(String device, String token) {
        if ("nexus.apps".equals(token)) { showApps(device, 0); return true; }
        if (token.startsWith("app_list_")) { showApps(device, Integer.parseInt(token.substring(9))); return true; }
        if (token.startsWith("app_open_")) {
            String id = token.substring(9);
            boolean bound = installations.activeForDevice(GlobalContext.getUserId(), device).stream().anyMatch(app -> app.id().equals(id));
            if (bound) {
                var installation = installations.get(GlobalContext.getUserId(), id);
                var definition = definitions.get(installation.appId(), installation.revision()).definition();
                var entries = definition.path("entries").fields();
                while (entries.hasNext()) {
                    var entry = entries.next();
                    if (entry.getValue().path("type").asText().equals("open")) {
                        runtime.entry(id, entry.getKey(), mapper.createObjectNode(), 0, device, pages.currentExpected(device)); break;
                    }
                }
            }
            return true;
        }
        if (!token.startsWith("app_")) return false;
        String user = GlobalContext.getUserId();
        for (var app : installations.activeForDevice(user, device)) {
            JsonNode route = app.projection().path("routes").path(token);
            if (route.isMissingNode()) continue;
            if (!configs.deploymentState(device, app.id()).map(BusinessConfigService.ActiveBusinessState::confirmedByDevice).orElse(false)) return true;
            var installation = installations.get(user, app.id());
            var definition = definitions.get(installation.appId(), installation.revision()).definition();
            var entry = definition.path("entries").path(route.path("entry").asText());
            var event = mapper.createObjectNode().put("deviceId", device);
            if (entry.path("type").asText().equals("menu")) event.put("value", entry.path("value").asText());
            else event.put("name", entry.path("event").asText());
            runtime.entry(app.id(), route.path("entry").asText(), event, route.path("offset").asInt(), device, pages.currentExpected(device));
            return true;
        }
        // An expired app token cannot fall through to a different execution engine.
        return true;
    }

    @EventListener
    public void ready(com.zwbd.agentnexus.sdui.v2.session.DeviceRuntimeReadyEvent event) {
        tasks.execute(event.deviceId(), "app:cleanup", () -> tenants.runWith(event.deviceId(), () -> {
            if (!installations.hasInactiveProjection(GlobalContext.getUserId(), event.deviceId())) return;
            var result = configs.refreshProjection(event.deviceId()).join();
            if (!result.ok()) throw new OperationFailure("terminal_cleanup_failed", 409, result.error(), null);
        }));
    }

    @EventListener
    public void synchronizedInstance(BusinessInstanceSyncEvent event) {
        tenants.runWith(event.deviceId(), () -> installations.deviceResult(event.deploymentId(), event.deviceId(), event.confirmed(), event.error()));
    }
}
