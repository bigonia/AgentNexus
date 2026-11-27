package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.List;

/** 将非镜像业务中显式配置的对端行为转换为该设备的本机视角。 */
public final class MirrorTransformer {

    private MirrorTransformer() {
    }

    /**
     * 生成镜像定义（槽位互换）。
     *
     * @param definition 带有对端槽位的原定义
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

        return BusinessDefinition.of(definition.id(), definition.name(), definition.description(), definition.devices(),
                uis, flows, definition.mirror());
    }

    private static DeviceRole swap(DeviceRole role) {
        if (role == null) {
            return DeviceRole.LOCAL;
        }
        return role == DeviceRole.LOCAL ? DeviceRole.TARGET : DeviceRole.LOCAL;
    }
}
