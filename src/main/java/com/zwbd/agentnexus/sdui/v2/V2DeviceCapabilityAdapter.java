package com.zwbd.agentnexus.sdui.v2;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceCapabilityQuery;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import com.zwbd.agentnexus.sdui.v2.capability.V2CapabilityProjection;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Projects the validated v2 wire schema into orchestration's smaller capability read model.
 *
 * <p>读的是"设备**声明过**的能力"：当前协商态优先，设备离线或平台重启后回落到留存的关联
 * （增量 1）。这条读路径只服务编辑期——编译、诊断与动作清单要能在设备离线时工作
 * （业务模型 §10）。下发门禁不经过这里，它读的是 {@code schemaOf} 的当前态。</p>
 */
@Component
public class V2DeviceCapabilityAdapter implements DeviceCapabilityQuery {

    private final CapabilityQueryService capabilities;

    public V2DeviceCapabilityAdapter(CapabilityQueryService capabilities) {
        this.capabilities = capabilities;
    }

    @Override
    public Optional<DeviceCapabilities> capabilitiesOf(String deviceId) {
        return capabilities.knownSchemaOf(deviceId).map(V2CapabilityProjection::from);
    }
}
