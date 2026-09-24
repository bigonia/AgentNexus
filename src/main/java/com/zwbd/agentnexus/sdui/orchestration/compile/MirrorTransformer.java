package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.List;

/**
 * 镜像：对一份双设备业务定义做**槽位互换**的机械变换（R23）。
 *
 * <h2>镜像是什么、不是什么</h2>
 * <p>镜像回答"两端逻辑一致时，对端设备那半边的配置长什么样"。它**不是**新定义，而是把
 * {@code local ↔ target} 互换后得到的一份等价定义——步骤目标、界面归属、设备触发器的界面都换边。
 * 换完之后，{@link SceneCompiler} 按 {@code LOCAL} 编译它，得到的正是"对端设备该收到的规则"。</p>
 *
 * <p>为什么用"变换 + 编译"而不是"直接按 {@code TARGET} 编译原定义"：因为外部触发器只归本机
 * （路由键是"本机那一侧的实例"，§14 平台承担表；{@code DeploymentFreezeService} 也只给本机发凭据）。
 * 直接按 {@code TARGET} 编译会把外部触发器的环节也下沉到对端，而对端不接受外部调用。变换后外部
 * 触发器仍在"本机"（变换后仍是 LOCAL 视角），只有设备触发器和步骤目标换边——语义才对。</p>
 *
 * <h2>单设备自动失效（R23）</h2>
 * <p>单设备形态没有可互换的对象，本类不产出。{@link BusinessDefinition#mirrorEffective()} 已经
 * 表达了这个判定（{@code mirror && !singleDevice}），调用方据此决定是否调本类。</p>
 */
public final class MirrorTransformer {

    private MirrorTransformer() {
    }

    /**
     * 生成镜像定义（槽位互换）。
     *
     * @param definition 原定义；必须 {@code mirrorEffective()}
     * @return 槽位互换后的定义。外部触发器**保留**（仍属本机视角），设备触发器界面与步骤目标换边。
     */
    public static BusinessDefinition mirror(BusinessDefinition definition) {
        // 界面归属换边
        List<UiResource> uis = new ArrayList<>();
        for (UiResource ui : definition.uis()) {
            uis.add(ui.withOwner(swap(ui.owner())));
        }

        // 环节：设备触发器的界面换边（外部触发器不动），步骤目标换边（平台步骤不动）
        List<Flow> flows = new ArrayList<>();
        for (Flow flow : definition.flows()) {
            FlowEntry entry = flow.entry();
            FlowEntry mirroredEntry = entry;
            if (entry != null && entry.isDevice() && entry.ui() != null) {
                // 设备触发器挂在界面上；界面 owner 换边后，这个触发器随之归到另一端
                // 但界面 key 不变——变换的是"这个界面归谁"，不是"挂到哪个界面"
                mirroredEntry = entry;
            }
            List<FlowStep> steps = new ArrayList<>();
            for (FlowStep step : flow.steps()) {
                if (step.target() != null) {
                    steps.add(step.withTarget(swap(step.target())));
                } else {
                    steps.add(step);
                }
            }
            flows.add(Flow.of(flow.key(), mirroredEntry, steps));
        }

        return BusinessDefinition.of(definition.id(), definition.name(), definition.devices(),
                uis, flows, definition.mirror());
    }

    private static DeviceRole swap(DeviceRole role) {
        if (role == null) {
            return DeviceRole.LOCAL;
        }
        return role == DeviceRole.LOCAL ? DeviceRole.TARGET : DeviceRole.LOCAL;
    }
}
