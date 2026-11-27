package com.zwbd.agentnexus.sdui.agent;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.persistence.SduiDevice;
import com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Agent 接入的设备发现（AGENT_ACCESS_DESIGN §3.1 / §4.1）。
 *
 * <p>对外只暴露稳定设备 ID、可理解的名称、在线状态与能力清单引用（profileId）——
 * 不暴露握手、传输、协议同步等细节。账号边界与平台其余管理面同源：
 * 设备归属读 {@code sdui_device.owner_user_id}，在线态只认 v2 连接注册表。</p>
 */
@Service
public class AgentDeviceService {

    private final SduiDeviceRepository devices;
    private final CapabilityQueryService capabilities;
    private final AgentProfileService profiles;

    public AgentDeviceService(SduiDeviceRepository devices, CapabilityQueryService capabilities,
                              AgentProfileService profiles) {
        this.devices = devices;
        this.capabilities = capabilities;
        this.profiles = profiles;
    }

    /** 当前账号下的全部设备（默认开放账号内全量操作，暂不做设备级细粒度授权）。 */
    public List<Map<String, Object>> listDevices() {
        return listForUser(GlobalContext.getUserId());
    }

    public List<Map<String, Object>> listForUser(String owner) {
        return devices.findByOwnerUserId(owner).stream()
                .sorted(java.util.Comparator.comparing(SduiDevice::getDeviceId))
                .map(this::deviceEntry)
                .toList();
    }

    /** 校验设备归属当前账号（§3.1 账号设备归属边界）。 */
    public boolean ownsDevice(String deviceId) {
        return ownedDevice(deviceId).isPresent();
    }

    /** 设备归属 + 设备名的联合查询（执行路径用）。 */
    public Optional<SduiDevice> ownedDevice(String deviceId) {
        String owner = GlobalContext.getUserId();
        if (deviceId == null || deviceId.isBlank()) {
            return Optional.empty();
        }
        return devices.findByOwnerUserIdAndDeviceIdIn(owner, List.of(deviceId)).stream().findFirst();
    }

    private Map<String, Object> deviceEntry(SduiDevice device) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("id", device.getDeviceId());
        entry.put("name", device.getName());
        entry.put("online", capabilities.online(device.getDeviceId()));
        entry.put("lastSeenAt", device.getLastSeenAt());
        entry.put("claimedAt", device.getClaimedAt());
        entry.put("notes", device.getNotes());
        return entry;
    }
}
