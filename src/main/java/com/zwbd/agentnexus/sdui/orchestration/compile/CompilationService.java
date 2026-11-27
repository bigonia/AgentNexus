package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.contract.DeviceCapabilityQuery;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 每个冻结计划均使用所属设备的本机视角。
 * 镜像启用时两端使用相同的本机行为；未启用时，将显式对端配置转换为该设备视角。
 * 对外入口只保留在部署锚点，对端仅保留设备入口。
 */
@Service
public class CompilationService {

    private final DeviceCapabilityQuery capabilities;

    public CompilationService(DeviceCapabilityQuery capabilities) {
        this.capabilities = capabilities;
    }

    private com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService creations;

    @org.springframework.beans.factory.annotation.Autowired
    public void setCreations(com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService service) { this.creations = service; }

    /**
     * 一次部署的完整编译结果。
     *
     * @param devices {@code deviceId → 该设备的编译结果}，只含"被分到了计划"的设备
     * @param problems 编译期错误（显式拒绝等），跨设备汇总
     */
    public record Outcome(Map<String, SceneCompiler.Result> devices, List<ConfigProblem> problems,
                          Map<String, BusinessDefinition> definitions) {

        public boolean ok() {
            return problems.stream().noneMatch(ConfigProblem::isError);
        }

        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }
    }

    /**
     * 编译一次部署。
     *
     * @param definition    业务定义（已通过 M4 校验）
     * @param catalog       触发器目录（已通过 M2 校验）
     * @param localDeviceId 本机设备
     * @param targetDeviceIds 对端设备集合；业务没声明对端时为空
     */
    public Outcome compile(BusinessDefinition definition, TriggerCatalog catalog,
                           String localDeviceId, List<String> targetDeviceIds) {
        Map<String, SceneCompiler.Result> devices = new LinkedHashMap<>();
        List<ConfigProblem> problems = new ArrayList<>();
        Map<String, BusinessDefinition> definitions = new LinkedHashMap<>();

        DeviceCapabilities localSchema = localDeviceId == null ? null
                : capabilities.capabilitiesOf(localDeviceId).orElse(null);
        SceneCompiler.Result local =
                SceneCompiler.compile(definition, catalog, DeviceRole.LOCAL, localSchema);
        devices.put(localDeviceId, local);
        definitions.put(localDeviceId, definition);
        problems.addAll(local.problems());

        boolean declaresTarget = definition.devices().declaresTarget();
        if (declaresTarget && targetDeviceIds != null) {
            // 镜像复制本机相对行为；非镜像才转换显式对端角色。
            BusinessDefinition targetDefinition = definition.mirrorEffective() ? definition : MirrorTransformer.mirror(definition);
            // External credentials only route to the deployment anchor. Each target gets its own device entries.
            BusinessDefinition mirrored = targetDefinition.withFlows(targetDefinition.flows().stream()
                    .filter(flow -> flow.entry() != null && (flow.entry().isInitialization() ? definition.mirrorEffective() : !flow.entry().isExternal())).toList());
            TriggerCatalog targetCatalog = TriggerCatalog.compile(mirrored).catalog();
            for (String targetDeviceId : targetDeviceIds) {
                DeviceCapabilities targetSchema = capabilities.capabilitiesOf(targetDeviceId).orElse(null);
                SceneCompiler.Result target =
                        SceneCompiler.compile(mirrored, targetCatalog, DeviceRole.LOCAL, targetSchema);
                devices.put(targetDeviceId, target);
                definitions.put(targetDeviceId, mirrored);
                problems.addAll(target.problems());
            }
        }

        if (creations != null) definitions.forEach((sourceDevice, candidate) -> {
            for (var flow : candidate.flows()) for (int index = 0; index < flow.steps().size(); index++) {
                var step = flow.steps().get(index);
                if (!com.zwbd.agentnexus.sdui.resource.creation.StudioCreationService.handles(step.action())) continue;
                try {
                    creations.resolve(step, null);
                    var consumers = step.target() == DeviceRole.LOCAL ? (sourceDevice == null ? List.<String>of() : List.of(sourceDevice))
                            : step.target() == DeviceRole.TARGET ? java.util.Objects.equals(sourceDevice, localDeviceId)
                            ? (targetDeviceIds == null ? List.<String>of() : targetDeviceIds) : (localDeviceId == null ? List.<String>of() : List.of(localDeviceId)) : List.<String>of();
                    for (String consumer : consumers) creations.preflight(consumer, step, true);
                } catch (IllegalArgumentException invalid) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.ACTION_NOT_SINKABLE,
                            "flows[" + flow.key() + "].steps[" + index + "].with.creationId", "可用作品和兼容设备", invalid.getMessage(), "选择正确的作品固定版本"));
                }
            }
        });
        return new Outcome(devices, problems, definitions);
    }
}
