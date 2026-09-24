package com.zwbd.agentnexus.sdui.orchestration.compile;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.trigger.TriggerCatalog;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityQueryService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 编译编排：把一份业务定义编译成<b>每台设备</b>的 scenes + 平台步骤（M5 的对外入口）。
 *
 * <h2>为什么要有这一层</h2>
 * <p>{@link SceneCompiler} 只做"一份定义 → 一个角色"的编译；本类回答"一次部署涉及哪几台设备、
 * 每台该拿到什么"。它把按角色的编译、镜像（R23）、能力 Schema 注入（{@link CapabilityQueryService}）
 * 三者编排在一起，产出 {@code deviceId → 编译结果} 的映射——冻结（M2.3）与部署（M8）都消费它。</p>
 *
 * <h2>镜像怎么做</h2>
 * <p>对端设备的 scenes 有两条路：</p>
 * <ul>
 *   <li>业务没声明对端（单设备）→ 只编译本机，{@code mirror} 自动失效（R23）；</li>
 *   <li>声明了对端 → 用 {@link MirrorTransformer} 做槽位互换，再按 {@code LOCAL} 编译镜像定义。
 *       这样外部触发器仍只归本机（变换后仍是 LOCAL 视角），只有设备触发器与步骤目标换边。</li>
 * </ul>
 */
@Service
public class CompilationService {

    private final CapabilityQueryService capabilities;

    public CompilationService(CapabilityQueryService capabilities) {
        this.capabilities = capabilities;
    }

    /**
     * 一次部署的完整编译结果。
     *
     * @param devices {@code deviceId → 该设备的编译结果}，只含"被分到了计划"的设备
     * @param problems 编译期错误（显式拒绝等），跨设备汇总
     */
    public record Outcome(Map<String, SceneCompiler.Result> devices, List<ConfigProblem> problems) {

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
     * @param targetDeviceId 对端设备；业务没声明对端时为 {@code null}
     */
    public Outcome compile(BusinessDefinition definition, TriggerCatalog catalog,
                           String localDeviceId, String targetDeviceId) {
        Map<String, SceneCompiler.Result> devices = new LinkedHashMap<>();
        List<ConfigProblem> problems = new ArrayList<>();

        CapabilitySchemaV2 localSchema = localDeviceId == null ? null
                : capabilities.schemaOf(localDeviceId).orElse(null);
        SceneCompiler.Result local =
                SceneCompiler.compile(definition, catalog, DeviceRole.LOCAL, localSchema);
        devices.put(localDeviceId, local);
        problems.addAll(local.problems());

        boolean declaresTarget = definition.devices().declaresTarget();
        if (declaresTarget && targetDeviceId != null) {
            CapabilitySchemaV2 targetSchema = capabilities.schemaOf(targetDeviceId).orElse(null);
            // 对端用镜像定义（槽位互换后按 LOCAL 编译），而不是直接按 TARGET 编译原定义：
            // 外部触发器只归本机，直接按 TARGET 会把它们也下沉到对端。
            BusinessDefinition mirrored = MirrorTransformer.mirror(definition);
            SceneCompiler.Result target =
                    SceneCompiler.compile(mirrored, catalog, DeviceRole.LOCAL, targetSchema);
            devices.put(targetDeviceId, target);
            problems.addAll(target.problems());
        }

        return new Outcome(devices, problems);
    }
}
