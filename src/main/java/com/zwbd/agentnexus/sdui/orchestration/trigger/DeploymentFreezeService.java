package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.resource.BusinessMaterialService;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.compile.CompilationService;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.plan.ScenePlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigGate;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentSnapshot;
import com.zwbd.agentnexus.sdui.orchestration.validate.SceneBudget;
import com.zwbd.agentnexus.sdui.device.contract.DeviceOwnershipQuery;
import com.zwbd.agentnexus.sdui.orchestration.contract.InteractionTokenPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Saves and compiles the version used by a deployment. Device installation follows in the same request. */
@Slf4j
@Service
@Transactional(isolation = Isolation.SERIALIZABLE)
public class DeploymentFreezeService {

    private final BusinessDefinitionStore definitions;
    private final BusinessDeploymentStore deployments;
    private final InteractionTokenPort tokenService;
    private final ConfigGate configGate;
    private final CompilationService compilation;
    private final DeviceOwnershipQuery deviceOwnership;
    private final BusinessMaterialService materials;

    public DeploymentFreezeService(BusinessDefinitionStore definitions,
                                   BusinessDeploymentStore deployments,
                                   InteractionTokenPort tokenService,
                                   ConfigGate configGate,
                                   CompilationService compilation,
                                   DeviceOwnershipQuery deviceOwnership,
                                   BusinessMaterialService materials) {
        this.definitions = definitions;
        this.deployments = deployments;
        this.tokenService = tokenService;
        this.configGate = configGate;
        this.compilation = compilation;
        this.deviceOwnership = deviceOwnership;
        this.materials = materials;
    }

    /**
     * 保存本次部署使用的业务定义。
     *
     * @param businessId     业务定义 id（当前版本）
     * @param localDeviceId  本机槽位绑定的设备；必填（R22：本机是锚点）
     * @param targetDeviceIds 对端设备集合；业务声明了 target 时至少绑定一台
     */
    public FreezeOutcome freeze(String businessId, String localDeviceId, List<String> targetDeviceIds) {
        return freeze(businessId, localDeviceId, targetDeviceIds, null);
    }

    /** Compile the current revision and bindings without persisting a deployment or issuing credentials. */
    public Preparation prepare(String businessId, String localDeviceId, List<String> targetDeviceIds, Integer expectedRevision) {
        if (localDeviceId == null || localDeviceId.isBlank()) {
            return rejectedPreparation(FreezeOutcome.Codes.LOCAL_DEVICE_REQUIRED,
                    "必须指定本机设备（本机是必填锚点）", List.of());
        }
        Optional<BusinessDefinitionStore.Stored> found = definitions.find(businessId);
        if (found.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.UNKNOWN_BUSINESS,
                    "找不到业务定义：" + businessId, List.of());
        }
        BusinessDefinitionStore.Stored stored = found.get();
        if (expectedRevision != null && stored.revision() != expectedRevision) {
            return rejectedPreparation(FreezeOutcome.Codes.EDIT_CONFLICT,
                    "业务已在其他位置修改；请重新读取并校验后再部署", List.of());
        }
        BusinessDefinition sourceDefinition = stored.definition();
        BusinessDefinition definition;

        // 冻结代表"这是要被下发的配置"（「部署成功」必须等价于「配置能被终端接受」）。
        // 因此先把 M4 的全量配置校验过一遍：引用 / 类型 / 额度 / 菜单冲突 / 对端条件式任一条不过，
        // 冻结就被拒绝，而不是把一份**明知不行**的配置落成一条看着成功的部署记录。
        // 用 ConfigGate 而不是直接依赖校验器，是为了不把 trigger 与 validate 两个包连成环。
        List<ConfigProblem> blockers = configGate.blockers(sourceDefinition);
        if (!blockers.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.CONFIG_INVALID,
                    "配置校验未通过，部署被拒绝（共 " + blockers.size() + " 处问题）",
                    blockers.stream().map(ConfigProblem::toString).toList());
        }

        try { definition = materials.freeze(sourceDefinition); }
        catch (RuntimeException error) {
            return rejectedPreparation(FreezeOutcome.Codes.CONFIG_INVALID, "素材无法解析，部署被拒绝", List.of(error.getMessage()));
        }

        TriggerCatalog.Compilation compilation = TriggerCatalog.compile(definition);
        if (!compilation.ok()) {
            // 触发器目录都编不出来就不能冻结：冻结代表"这是要被下发的配置"，把一份明知有问题的
            // 配置冻结下来，等于给"部署成功"造一个假结论。
            return rejectedPreparation(FreezeOutcome.Codes.TRIGGER_CATALOG_INVALID,
                    "触发器目录无法编译，部署被拒绝", compilation.messages());
        }
        TriggerCatalog catalog = compilation.catalog();

        List<String> normalizedTargets = targetDeviceIds == null ? List.of() : targetDeviceIds.stream()
                .map(id -> id == null ? null : id.trim()).toList();
        boolean needsTarget = definition.devices().declaresTarget();
        if (needsTarget && normalizedTargets.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.TARGET_DEVICE_REQUIRED,
                    "这个业务声明了对端槽位，必须至少绑定一台对端设备",
                    List.of());
        }
        if (!needsTarget && !normalizedTargets.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.TARGET_DEVICE_UNEXPECTED,
                    "这个业务没有声明对端槽位，不应绑定对端设备", normalizedTargets);
        }
        if (normalizedTargets.stream().anyMatch(id -> id == null || id.isBlank())) {
            return rejectedPreparation(FreezeOutcome.Codes.TARGET_DEVICE_REQUIRED,
                    "对端设备 id 不能为空", List.of());
        }
        if (normalizedTargets.contains(localDeviceId.trim())) {
            return rejectedPreparation(FreezeOutcome.Codes.DEVICE_ROLES_MUST_BE_DISTINCT,
                    "本机不能同时作为对端设备", List.of(localDeviceId.trim()));
        }
        if (normalizedTargets.size() != new java.util.LinkedHashSet<>(normalizedTargets).size()) {
            return rejectedPreparation(FreezeOutcome.Codes.DEVICE_ROLES_MUST_BE_DISTINCT,
                    "对端设备列表不能包含重复设备", normalizedTargets);
        }

        normalizedTargets = List.copyOf(normalizedTargets);
        List<String> ownershipErrors = validateDeviceOwnership(localDeviceId, normalizedTargets);
        if (!ownershipErrors.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.DEVICE_NOT_OWNED,
                    "设备未认领或不属于当前租户，部署被拒绝", ownershipErrors);
        }

        // 按设备角色编译各自的触发器目录与规则组；冻结计划自包含该设备的 scenes 和平台续接步骤。
        CompilationService.Outcome compiled = this.compilation.compile(definition, catalog,
                localDeviceId.trim(), normalizedTargets);
        if (!compiled.ok()) {
            // 编译期错误（动作不可下沉等，M5.5）与 M4 的配置期校验不同：它是"这份配置下不去"，
            // 冻结一份明知下不去的配置等于给"部署成功"造假结论。
            return rejectedPreparation(FreezeOutcome.Codes.COMPILE_FAILED,
                    "配置无法编译成终端规则，部署被拒绝", compiled.messages());
        }

        List<ConfigProblem> occupancyBlockers = checkInstalledSceneOccupancy(definition, catalog,
                localDeviceId.trim(), new com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan(catalog,
                        compiled.devices().get(localDeviceId.trim()).scenes(), List.of(), definition.uis()).projectedSceneCount(),
                normalizedTargets, compiled.devices());
        if (!occupancyBlockers.isEmpty()) {
            return rejectedPreparation(FreezeOutcome.Codes.CONFIG_INVALID,
                    "设备 scene 总量超过整机上限，部署被拒绝", occupancyBlockers.stream()
                            .map(ConfigProblem::toString).toList());
        }

        Map<String, com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan> frozenPlans = new LinkedHashMap<>();
        for (Map.Entry<String, SceneCompiler.Result> entry : compiled.devices().entrySet()) {
            String deviceId = entry.getKey();
            var deviceDefinition = compiled.definitions().get(deviceId);
            var plan = new com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan(
                    TriggerCatalog.compile(deviceDefinition).catalog(),
                    entry.getValue().scenes(), entry.getValue().platformSteps(), deviceDefinition.uis());
            frozenPlans.put(deviceId, plan);
        }

        DeviceBindings slotBindings = new DeviceBindings(localDeviceId.trim(), normalizedTargets);

        return new Preparation(definition, stored.revision(), slotBindings, java.util.Collections.unmodifiableMap(new LinkedHashMap<>(frozenPlans)), catalog, null);
    }

    public record Preparation(BusinessDefinition definition, int revision, DeviceBindings bindings,
                              Map<String, com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan> plans,
                              TriggerCatalog catalog, FreezeOutcome.Rejected rejection) { }

    private static Preparation rejectedPreparation(String code, String message, List<String> details) {
        return new Preparation(null, 0, null, Map.of(), null,
                new FreezeOutcome.Rejected(code, message, details));
    }

    public FreezeOutcome freeze(String businessId, String localDeviceId, List<String> targetDeviceIds, Integer expectedRevision) {
        Preparation prepared = prepare(businessId, localDeviceId, targetDeviceIds, expectedRevision);
        if (prepared.rejection() != null) return prepared.rejection();
        var definition = prepared.definition();
        var slotBindings = prepared.bindings();
        var frozenPlans = prepared.plans();
        var catalog = prepared.catalog();
        var normalizedTargets = slotBindings.targets();

        // 从本次读取到的当前定义直接生成部署快照；运行时不会依赖定义修订历史。
        DeploymentSnapshot deployment =
                deployments.create(definition.id(),
                        BusinessDefinitionCodec.toMap(definition), slotBindings, frozenPlans);

        // 对外凭据只发给本机：路由键的另一半是"本机那一侧的实例"（业务模型 §14 环节③的注释）。
        // 对端不直接接受外部调用——它由本机的环节在运行期进入（业务模型 §12「远程进入」）。
        String credential = null;
        if (catalog.hasExternal()) {
            credential = tokenService.issueExternalCredential(localDeviceId.trim(), definition.id(), deployment.id());
        }


        log.info("业务定义已冻结: business={}, version={}, deployment={}, triggers={}, initializationFlow={}",
                definition.id(), prepared.revision(), deployment.id(), catalog.entries().size(), catalog.initializationFlowKey());
        return new FreezeOutcome.Frozen(deployment.id(), definition.id(),
                localDeviceId.trim(), normalizedTargets,
                catalog.entries().stream().map(TriggerEntry::describe).toList(),
                catalog.initializationFlowKey(), credential);
    }

    private List<ConfigProblem> checkInstalledSceneOccupancy(BusinessDefinition definition, TriggerCatalog catalog,
                                                              String localDeviceId,
                                                              int localRequested,
                                                              List<String> targetDeviceIds,
                                                              Map<String, SceneCompiler.Result> compiledDevices) {
        List<ConfigProblem> blockers = new java.util.ArrayList<>();
        int localOccupied = occupiedScenes(localDeviceId, definition.id());
        addCapacityBlocker(blockers, "local device " + localDeviceId, localOccupied, localRequested);
        for (String targetDeviceId : targetDeviceIds) {
            int occupied = occupiedScenes(targetDeviceId, definition.id());
            int requested = new com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan(catalog,
                    compiledDevices.get(targetDeviceId).scenes(), List.of(), definition.uis()).projectedSceneCount();
            addCapacityBlocker(blockers, "target device " + targetDeviceId, occupied, requested);
        }
        return List.copyOf(blockers);
    }

    private int occupiedScenes(String deviceId, String replacingBusinessId) {
        return deployments.activeAppliedOfDevice(deviceId).stream()
                .filter(installed -> !replacingBusinessId.equals(installed.businessId()))
                .mapToInt(installed -> installed.planOf(deviceId)
                        .map(plan -> plan.projectedSceneCount()).orElse(0))
                .sum();
    }

    private static void addCapacityBlocker(List<ConfigProblem> blockers, String device,
                                          int occupied, int requested) {
        if (occupied + requested <= SceneBudget.businessSceneLimit()) return;
        blockers.add(ConfigProblem.error(ConfigProblem.Codes.SCENE_QUOTA_EXCEEDED, "flows",
                "整机 ≤ " + SceneBudget.DEVICE_SCENE_LIMIT + " 个 scene，平台首页占 "
                        + SceneBudget.PLATFORM_HOME_SCENES + " 格，业务可用 " + SceneBudget.businessSceneLimit()
                        + "（" + device + " 已占 " + occupied + "，本业务可用 "
                        + Math.max(0, SceneBudget.businessSceneLimit() - occupied) + "）",
                device + " 上本业务占 " + requested + " + 已占用 " + occupied + " = " + (occupied + requested),
                "减少该设备上的环节，或先卸载同机其他业务"));
    }

    private List<String> validateDeviceOwnership(String localDeviceId, List<String> targetDeviceIds) {
        String currentUser = GlobalContext.getUserId();
        List<String> errors = new java.util.ArrayList<>();
        validateDeviceOwner("local", localDeviceId, currentUser, errors);
        for (String deviceId : targetDeviceIds) validateDeviceOwner("target", deviceId, currentUser, errors);
        return errors;
    }

    private void validateDeviceOwner(String slot, String deviceId, String currentUser, List<String> errors) {
        deviceOwnership.findOwnership(deviceId.trim()).ifPresentOrElse(device -> {
            if (!device.claimed()) {
                errors.add("slot " + slot + " device is unclaimed: " + deviceId);
            } else if (!java.util.Objects.equals(currentUser, device.ownerUserId())) {
                errors.add("slot " + slot + " device belongs to another user: " + deviceId);
            }
        }, () -> errors.add("slot " + slot + " device does not exist: " + deviceId));
    }
}
