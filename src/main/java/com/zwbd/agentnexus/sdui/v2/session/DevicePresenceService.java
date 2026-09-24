package com.zwbd.agentnexus.sdui.v2.session;

import com.zwbd.agentnexus.sdui.model.SduiDevice;
import com.zwbd.agentnexus.sdui.repo.SduiDeviceRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

/**
 * v2 连接的设备在场记录（首次接触建档 + 上线下线）。
 *
 * <h2>为什么 v2 需要自己的一份</h2>
 * <p>旧协议栈靠终端周期性心跳建档（{@code DeviceLifecycleService.onHeartbeat}），v2 指南里
 * <b>没有心跳</b>——{@code device.hello} 就是首次接触。因此 v2 若不在连接建立时建档，
 * 设备行永远不存在，后果是管理面看不到设备、部署记录无法按设备归属、执行记录没有主体。</p>
 *
 * <p>不复用 {@code DeviceLifecycleService}：那个类承载的是旧协议的配网码 / 心跳 / 离线扫描，
 * 属于 P5c 的待清理范围。把 v2 依赖挂进去会让它无法被整块删除，也会把两套协议的设备语义搅在一起。</p>
 *
 * <h2>为什么这里不需要租户上下文</h2>
 * <p>{@code sdui_device} 是<b>全局表</b>（归属写在 {@code owner_user_id} 列，没有
 * {@code @TenantId}），所以 WebSocket 线程（无 HTTP 上下文、租户会退化成 {@code default}）
 * 读写它是安全的。真正需要 {@link DeviceTenantContext} 的是部署 / 运行 / UI 这些租户表。</p>
 *
 * <h2>新建时归属留空</h2>
 * <p>与旧心跳路径一致：新设备写成 {@code ownerUserId = ""}、{@code registrationStatus = UNCLAIMED}。
 * 这样它就<b>不会</b>出现在任何租户的设备列表里，直到被认领（M8）。把未认领设备直接挂到某个租户名下
 * 是越权——平台在认领前根本不知道它属于谁。</p>
 */
@Slf4j
@Service
public class DevicePresenceService {

    private final SduiDeviceRepository devices;

    public DevicePresenceService(SduiDeviceRepository devices) {
        this.devices = devices;
    }

    /**
     * 连接建立：建档（若不存在）并标记在线。
     *
     * @param deviceId  来自连接 query，已由接入层校验非空
     * @param sessionId 本次连接的会话 id，用于断开时判断"这次断开是否属于当前连接"
     */
    @Transactional
    public void markConnected(String deviceId, String sessionId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        boolean created = false;
        SduiDevice device = devices.findById(deviceId).orElse(null);
        if (device == null) {
            device = new SduiDevice();
            device.setDeviceId(deviceId);
            device.setName("device-" + deviceId);
            device.setOwnerUserId("");
            device.setRegistrationStatus("UNCLAIMED");
            created = true;
        }

        LocalDateTime now = LocalDateTime.now();
        device.setStatus("ONLINE");
        device.setConnectedAt(now);
        device.setLastSeenAt(now);
        device.setSessionId(sessionId);
        device.setConnectionCount((device.getConnectionCount() == null ? 0 : device.getConnectionCount()) + 1);
        devices.save(device);

        log.info("v2 设备在场已记录: device={}, session={}, created={}, connectionCount={}",
                deviceId, sessionId, created, device.getConnectionCount());
    }

    /**
     * 连接关闭：把设备标记离线。
     *
     * <p>若设备当前的 {@code sessionId} 已被新连接替换（接管），本次断开属于<b>旧会话</b>，
     * 不能把设备标成离线——否则接管后设备会在管理面上显示为离线，但实际是在线的。</p>
     */
    @Transactional
    public void markDisconnected(String deviceId, String sessionId) {
        if (deviceId == null || deviceId.isBlank()) {
            return;
        }
        devices.findById(deviceId).ifPresent(device -> {
            if (sessionId != null && !sessionId.equals(device.getSessionId())) {
                log.debug("旧会话断开，设备在线态由新连接代表，不标记离线: device={}, closingSession={}, currentSession={}",
                        deviceId, sessionId, device.getSessionId());
                return;
            }
            device.setStatus("OFFLINE");
            device.setSessionId(null);
            device.setLastSeenAt(LocalDateTime.now());
            devices.save(device);
            log.info("v2 设备已标记离线: device={}, session={}", deviceId, sessionId);
        });
    }
}
