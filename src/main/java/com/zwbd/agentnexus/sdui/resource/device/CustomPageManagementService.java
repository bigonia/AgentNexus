package com.zwbd.agentnexus.sdui.resource.device;

import com.zwbd.agentnexus.sdui.v2.resource.SdInventoryReconciler;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;

/** A page belongs to a module; device removal always operates on the complete module. */
@Service
@RequiredArgsConstructor
public class CustomPageManagementService {
    private final DeviceResourceService devices;
    private final LuaUiService lua;
    private final LuaDeploymentService deployments;
    private final SdInventoryReconciler inventory;
    private final ResourceRemovalService removal;

    public record Removal(boolean removed, boolean restartRequired, String message) {}

    public Removal removeModule(String device, String hash, boolean confirmed) {
        devices.assertOwnedDevice(device);
        if (!confirmed) throw new IllegalArgumentException("请确认删除整个页面模块及其中所有页面");
        if (hash == null || !hash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("页面模块标识无效");
        if (deployments.history(device).stream().anyMatch(d -> List.of("preparing", "importing", "selecting",
                "awaiting_restart", "restart_requested", "verifying").contains(d.state())))
            throw new IllegalStateException("请先完成当前页面下发，再删除模块");
        var scan = inventory.reconcile(device).join();
        if (!scan.complete()) throw new IllegalStateException("设备资源清单尚未确认");
        var resource = devices.snapshot(device).items().stream().filter(r -> hash.equals(r.sha256()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("设备上不存在此模块"));
        if (!"lua_ui".equals(resource.type())) throw new IllegalArgumentException("资源不是页面模块");
        var state = lua.status(device);
        if (!state.confirmed() || state.state() == null) throw new IllegalStateException("设备页面状态尚未确认");
        boolean restart = hash.equals(state.state().path("boot_sha256").asText());
        if (hash.equals(state.state().path("configured_sha256").asText())) {
            var disabled = lua.disable(device);
            if (!disabled.confirmed()) throw new IllegalStateException("模块停用未确认，请刷新后重试");
        }
        var result = removal.remove(device, hash, 30_000).join();
        if (!result.removed()) throw new IllegalStateException(result.error() == null ? "模块删除未确认" : result.error());
        return new Removal(true, restart, restart ? "模块资源已删除，当前运行页面在重启后停用" : "模块资源已删除");
    }
}
