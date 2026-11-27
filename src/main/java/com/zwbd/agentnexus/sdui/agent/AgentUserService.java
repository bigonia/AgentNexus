package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.device.service.DeviceDetailQueryService;
import com.zwbd.agentnexus.sdui.device.service.SduiDeviceService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;

/** Onboarding and durable ownership are available without a platform login. */
@Service
@RequiredArgsConstructor
public class AgentUserService {
    private final PlatformUserService users;
    private final SduiDeviceService management;
    private final DeviceDetailQueryService details;
    private final AgentDeviceService devices;

    public Map<String, Object> introduction() {
        return Map.of("ok", true, "product", "AgentNexus", "description", "通过 Agent 使用智能终端展示内容、更新进度、发送通知和管理素材。",
                "gettingStarted", java.util.List.of("MCP先通过 nexus_discover(name) 读取 get_current_user/list_devices 的契约，再用 nexus_read(operation,arguments) 调用。",
                        "没有设备时，让用户从在线未绑定终端获取6位绑定码，调用 claim_device；不要索取平台登录密码。",
                        "认领后可直接 show_content、notify 或 speak；设备需在线且支持对应能力。",
                        "离线设备仍归属于用户，可通过 get_device 查看最后已知信息；历史状态不代表当前物理状态。",
                        "需要可复用自动化时，授权业务编辑后先 nexus_guide(topic=workflow)，再按需发现并读取 workflow_get_contract 的各个 section，读取自动化定义契约；review、save 后使用 run 或 enable，执行另需自动化执行授权。"),
                "ownership", "设备长期归属于用户，更换或撤销 Token 不解绑。release_device 解除设备归属，不是清除画面。",
                "limitations", java.util.List.of("用户 Token 不能访问管理后台或其他用户资源。", "离线控制不会默认排队。", "执行确认不等于物理显示或播放已经完成。"));
    }

    public Map<String, Object> current() {
        var user = users.current();
        return Map.of("ok", true, "user", Map.of("id", user.id(), "name", user.name(), "deviceCount", user.deviceCount(),
                "createdAt", user.createdAt()));
    }

    public Map<String, Object> rename(String name) {
        users.update(GlobalContext.getUserId(), name, null);
        return current();
    }

    public Map<String, Object> claim(String code, String name) {
        var device = management.claimByCode(code, name);
        return Map.of("ok", true, "device", Map.of("id", device.deviceId(), "name", device.name()), "ownership", "claimed");
    }

    public Map<String, Object> device(String id) {
        requireOwned(id);
        var detail = details.query(id).orElseThrow(() -> new IllegalArgumentException("设备不存在或不可访问"));
        var view = new LinkedHashMap<String, Object>();
        view.put("id", detail.deviceId());
        view.put("name", detail.name());
        view.put("notes", detail.notes());
        view.put("online", "ONLINE".equals(detail.status()));
        view.put("claimedAt", detail.claimedAt());
        view.put("lastSeenAt", detail.lastSeenAt());
        view.put("board", detail.board());
        view.put("boardKnown", detail.board() != null && !detail.board().isBlank());
        if (detail.board() == null || detail.board().isBlank())
            view.put("boardNotice", "终端能力未声明板型；不能据此推断终端模块缺失");


        view.put("lastTelemetry", detail.lastTelemetry());

        return Map.of("ok", true, "device", view, "stateNotice", "online 是当前连接状态；遥测与能力为最后已知数据，需结合时间判断，不能视为实时物理状态。");
    }

    public Map<String, Object> release(String id) {
        requireOwned(id);
        management.deleteDevice(id);
        return Map.of("ok", true, "deviceId", id, "ownership", "released", "physicalCleanupConfirmed", false,
                "reason", "原控制权已撤销，连接已断开；设备重新连接后生成新绑定码。设备本地内容的物理清理未确认。");
    }

    private void requireOwned(String id) {
        if (!devices.ownsDevice(id)) throw new IllegalArgumentException("设备不存在或不可访问");
    }
}
