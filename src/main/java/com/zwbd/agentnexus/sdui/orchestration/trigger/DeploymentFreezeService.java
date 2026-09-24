package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.compile.CompilationService;
import com.zwbd.agentnexus.sdui.orchestration.compile.SceneCompiler;
import com.zwbd.agentnexus.sdui.orchestration.compile.ScenePlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigGate;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessRunStore;
import com.zwbd.agentnexus.sdui.repo.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.v2.business.InteractionTokenService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 冻结：把一份业务定义编成**部署记录**，并激活首个环节。
 *
 * <h2>"冻结"与"部署"是两件事</h2>
 * <p>冻结 = 把"这次跑的是哪一版、触发器怎么路由"确定下来并落库；部署 = 再把配置推给设备。
 * 分开的理由是<strong>两者会分别失败</strong>：设备离线时配置推不下去（R17：不下发、不排队、明确失败），
 * 但"这一版被冻结了"仍然是事实，之后上线手动重试要用它。若合成一步，离线部署就什么都不留，
 * 用户看不出"我点过部署"。</p>
 *
 * <p>因此本类**不碰终端**：不发 {@code business.scenes.replace}、不推主视图。终端侧归 M5。</p>
 *
 * <h2>首个环节的激活（R21）</h2>
 * <p>首个环节没有触发器，由平台在部署时激活——本类就是那个"平台"。激活**不等于执行**：
 * 这里只登记一次调用（落一条 {@code triggerSource=implicit@deploy} 的执行记录），
 * 步骤怎么跑归 M6。登记与执行分开，是为了让"这次交互有没有开始过"在任何时刻都有答案，
 * 而执行失败时那条记录已经在了（R27：失败即中止并记录）。</p>
 */
@Slf4j
@Service
public class DeploymentFreezeService {

    private final BusinessDefinitionStore definitions;
    private final BusinessDeploymentStore deployments;
    private final InteractionTokenService tokenService;
    private final BusinessRunStore runs;
    private final ConfigGate configGate;
    private final CompilationService compilation;
    private final SduiDeviceRepository devices;

    public DeploymentFreezeService(BusinessDefinitionStore definitions,
                                   BusinessDeploymentStore deployments,
                                   InteractionTokenService tokenService,
                                   BusinessRunStore runs,
                                   ConfigGate configGate,
                                   CompilationService compilation,
                                   SduiDeviceRepository devices) {
        this.definitions = definitions;
        this.deployments = deployments;
        this.tokenService = tokenService;
        this.runs = runs;
        this.configGate = configGate;
        this.compilation = compilation;
        this.devices = devices;
    }

    /**
     * 冻结一份定义并激活首个环节。
     *
     * @param businessId     业务定义 id（当前版本）
     * @param localDeviceId  本机槽位绑定的设备；必填（R22：本机是锚点）
     * @param targetDeviceId 对端槽位绑定的设备；业务声明了 target 时必填
     */
    public FreezeOutcome freeze(String businessId, String localDeviceId, String targetDeviceId) {
        if (localDeviceId == null || localDeviceId.isBlank()) {
            return FreezeOutcome.rejected("local_device_required", "必须指定本机设备（本机是必填锚点）", List.of());
        }
        Optional<BusinessDefinitionStore.Stored> found = definitions.find(businessId);
        if (found.isEmpty()) {
            return FreezeOutcome.rejected("unknown_business", "找不到业务定义：" + businessId, List.of());
        }
        BusinessDefinitionStore.Stored stored = found.get();
        BusinessDefinition definition = stored.definition();

        // 冻结代表"这是要被下发的配置"（「部署成功」必须等价于「配置能被终端接受」）。
        // 因此先把 M4 的全量配置校验过一遍：引用 / 类型 / 额度 / 菜单冲突 / 对端条件式任一条不过，
        // 冻结就被拒绝，而不是把一份**明知不行**的配置落成一条看着成功的部署记录。
        // 用 ConfigGate 而不是直接依赖校验器，是为了不把 trigger 与 validate 两个包连成环。
        List<ConfigProblem> blockers = configGate.blockers(definition);
        if (!blockers.isEmpty()) {
            return FreezeOutcome.rejected("config_invalid",
                    "配置校验未通过，冻结被拒绝（共 " + blockers.size() + " 处问题）",
                    blockers.stream().map(ConfigProblem::toString).toList());
        }

        TriggerCatalog.Compilation compilation = TriggerCatalog.compile(definition);
        if (!compilation.ok()) {
            // 触发器目录都编不出来就不能冻结：冻结代表"这是要被下发的配置"，把一份明知有问题的
            // 配置冻结下来，等于给"部署成功"造一个假结论。
            return FreezeOutcome.rejected("trigger_catalog_invalid",
                    "触发器目录无法编译，冻结被拒绝", compilation.messages());
        }
        TriggerCatalog catalog = compilation.catalog();

        boolean needsTarget = definition.devices().declaresTarget();
        if (needsTarget && (targetDeviceId == null || targetDeviceId.isBlank())) {
            return FreezeOutcome.rejected("target_device_required",
                    "这个业务声明了对端槽位，必须绑定对端设备（对端可在部署时留空的前提是业务根本没用到它）",
                    List.of());
        }
        if (!needsTarget && targetDeviceId != null && !targetDeviceId.isBlank()) {
            return FreezeOutcome.rejected("target_device_unexpected",
                    "这个业务没有声明对端槽位，不应绑定对端设备", List.of());
        }

        List<String> ownershipErrors = validateDeviceOwnership(localDeviceId, targetDeviceId, needsTarget);
        if (!ownershipErrors.isEmpty()) {
            return FreezeOutcome.rejected("device_not_owned",
                    "设备未认领或不属于当前租户，冻结被拒绝", ownershipErrors);
        }

        // TODO(lcd085-refactor): M2 冻结的是**业务级触发器目录**，两台设备拿到同一份。
        //  逐台拆分（界面归属 owner 决定哪台设备收到哪条规则）属 M5.4「设备级 scene 分配与额度校验」；
        //  在此之前按设备各存一份是为了让 planOf(deviceId) 自包含，而不是声称两台的规则已经分好。
        // M5 起：冻结计划从"只有触发器目录"扩展为"触发器目录 + 编译产物（scenes + 平台步骤）"。
        // 编译产物回答"这台设备该收到什么规则、平台该接着做什么"，是运行时（M6）续接的唯一依据。
        CompilationService.Outcome compiled = this.compilation.compile(definition, catalog,
                localDeviceId.trim(), needsTarget ? targetDeviceId.trim() : null);
        if (!compiled.ok()) {
            // 编译期错误（动作不可下沉等，M5.5）与 M4 的配置期校验不同：它是"这份配置下不去"，
            // 冻结一份明知下不去的配置等于给"部署成功"造假结论。
            return FreezeOutcome.rejected("compile_failed",
                    "配置无法编译成终端规则，冻结被拒绝", compiled.messages());
        }

        Map<String, Object> frozenPlans = new LinkedHashMap<>();
        for (Map.Entry<String, SceneCompiler.Result> entry : compiled.devices().entrySet()) {
            String deviceId = entry.getKey();
            Map<String, Object> plan = new LinkedHashMap<>(TriggerPlanCodec.toDevicePlan(catalog));
            plan.putAll(ScenePlanCodec.toMap(entry.getValue(), definition.uis()));
            frozenPlans.put(deviceId, plan);
        }

        Map<String, Object> slotBindings = new LinkedHashMap<>();
        slotBindings.put("local", localDeviceId.trim());
        if (needsTarget) {
            slotBindings.put("target", targetDeviceId.trim());
        }

        // 冻结的是"保存那一刻的那一版"，不是"部署这一刻的当前版"
        BusinessDeploymentStore.Deployment deployment =
                deployments.create(definition.id(), stored.version(), slotBindings, frozenPlans);

        // 对外凭据只发给本机：路由键的另一半是"本机那一侧的实例"（业务模型 §14 环节③的注释）。
        // 对端不直接接受外部调用——它由本机的环节在运行期进入（业务模型 §12「远程进入」）。
        String credential = null;
        if (catalog.hasExternal()) {
            credential = tokenService.issueExternalCredential(localDeviceId.trim(), definition.id(), deployment.id());
        }

        Activated activated = activateInitialFlow(deployment, catalog, localDeviceId.trim());

        log.info("业务定义已冻结: business={}, version={}, deployment={}, triggers={}, initialFlow={}",
                definition.id(), stored.version(), deployment.id(), catalog.entries().size(), catalog.initialFlowKey());
        return new FreezeOutcome.Frozen(deployment.id(), definition.id(), stored.version(),
                localDeviceId.trim(), needsTarget ? targetDeviceId.trim() : null,
                catalog.entries().stream().map(TriggerEntry::describe).toList(),
                catalog.initialFlowKey(), credential, activated.runId(), activated.duplicate());
    }

    /**
     * 激活首个环节（R21）。
     *
     * <p>幂等：同一个部署重复激活只登记一次。幂等键用固定的 {@code "deploy"}，
     * 与"调用方给的幂等键"走同一条派生路径——不为平台自己造的触发单开一套去重口径。</p>
     */
    public Activated activateInitialFlow(BusinessDeploymentStore.Deployment deployment,
                                        TriggerCatalog catalog,
                                        String deviceId) {
        Optional<TriggerEntry> implicit = catalog.implicit();
        if (implicit.isEmpty()) {
            // 没有首个环节是**合法形态**：§14 的权威样例三个环节全都有触发器（R21 是"最多一个"，
            // 不是"至少一个"）。此时没有什么可以激活，不是错误。
            log.info("业务没有首个环节，部署不激活任何环节: deployment={}", deployment.id());
            return new Activated(null, false);
        }
        String source = TriggerEntry.SOURCE_IMPLICIT;
        String invocationId = TriggerInvocation.idFor(deployment.id(), deviceId, source, "deploy");
        Optional<BusinessRunStore.Run> existing = runs.findByInvocationId(deviceId, invocationId);
        if (existing.isPresent()) {
            return new Activated(existing.get().id(), true);
        }
        BusinessRunStore.Run run = runs.begin(deployment.businessId(), deployment.id(),
                deployment.businessVersion(), deviceId, implicit.get().flowKey(), source, invocationId);
        log.info("首个环节已激活: deployment={}, device={}, flow={}, run={}",
                deployment.id(), deviceId, implicit.get().flowKey(), run.id());
        return new Activated(run.id(), false);
    }

    /** 激活结果。 */
    public record Activated(String runId, boolean duplicate) {
    }

    /**
     * 部署记录是租户表，而设备消息运行时又按设备 owner 建立租户；两边必须在冻结时就是同一个人。
     * 未认领设备没有可安全承载部署的租户，因此不把 {@code default} 当成可部署的“公共空间”。
     */
    private List<String> validateDeviceOwnership(String localDeviceId, String targetDeviceId, boolean needsTarget) {
        String currentUser = GlobalContext.getUserId();
        List<String> errors = new java.util.ArrayList<>();
        validateDeviceOwner("local", localDeviceId, currentUser, errors);
        if (needsTarget) {
            validateDeviceOwner("target", targetDeviceId, currentUser, errors);
        }
        return errors;
    }

    private void validateDeviceOwner(String slot, String deviceId, String currentUser, List<String> errors) {
        devices.findById(deviceId.trim()).ifPresentOrElse(device -> {
            String owner = device.getOwnerUserId();
            if (owner == null || owner.isBlank()) {
                errors.add("slot " + slot + " device is unclaimed: " + deviceId);
            } else if (!currentUser.equals(owner)) {
                errors.add("slot " + slot + " device belongs to another user: " + deviceId);
            }
        }, () -> errors.add("slot " + slot + " device does not exist: " + deviceId));
    }
}
