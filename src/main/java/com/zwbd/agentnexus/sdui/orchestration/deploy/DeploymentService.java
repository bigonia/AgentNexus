package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.compile.ScenePlanCodec;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.store.BusinessDeploymentStore.Deployment;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfig;
import com.zwbd.agentnexus.sdui.v2.business.BusinessConfigService;
import com.zwbd.agentnexus.sdui.v2.display.PrimaryViewPublisher;
import com.zwbd.agentnexus.sdui.v2.display.ScreenOwnershipStore;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import com.zwbd.agentnexus.sdui.v2.transport.PlatformRequestService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * M8 部署下发：把一份**已冻结**的部署记录真正推给设备。
 *
 * <h2>"冻结"与"下发"为什么要分开</h2>
 * <p>{@code DeploymentFreezeService} 只把"这一版被冻结了"落库，**不碰终端**；本类才是那个把配置
 * 推给终端、把主视图推上屏的动作。分开的理由是两者会分别失败：设备离线时配置推不下去（R17：
 * 不下发、不排队、明确失败），但"被冻结了"仍然是事实，之后上线手动重试要用的正是这份冻结记录。
 * 若合成一步，离线部署就什么都不留，用户看不出"我点过部署"。</p>
 *
 * <h2>逐台状态、不回滚</h2>
 * <p>一次部署涉及多台设备，某台离线或拒绝，只更新那一台的状态（{@code updateDeviceStatus}），
 * 已经装好的那几台**不动**（R17 / R19）。所以本类按设备逐个处理，任何一台的失败都不中断其余设备。</p>
 *
 * <h2>下发序列（每台设备）</h2>
 * <ol>
 *   <li>从冻结计划还原这台设备的规则组草稿（{@code ScenePlanCodec.scenesOf}）；</li>
 *   <li>注入 token 与版本号（{@code prepareForDeployment}，上报 token 带 {@code deploymentId} +
 *       {@code flowKey}，M6 完整闭环的钥匙）；</li>
 *   <li>{@code business.scenes.replace} 下发；</li>
 *   <li>下发成功后推**初始界面**并激活首个 scene（R16：装上成功 = 显示第一个界面并激活其规则）。</li>
 * </ol>
 *
 * <h2>离线语义</h2>
 * <p>设备离线时第 3 步会在 {@code NOT_CONNECTED} 上失败。本类把它记成 {@code skipped}
 * （"离线未下发"），而不是 {@code failed}——离线是"还没装上"，不是"装坏了"；上线后调用方对这台
 * 设备重新调用本类即可（手动重试）。</p>
 */
@Slf4j
@Service
public class DeploymentService {

    private final BusinessDeploymentStore deployments;
    private final BusinessConfigService businessConfigs;
    private final PrimaryViewPublisher primaryViewPublisher;
    private final DeviceConnectionRegistry connections;
    private final ScreenOwnershipStore screenOwnership;

    public DeploymentService(BusinessDeploymentStore deployments,
                             BusinessConfigService businessConfigs,
                             PrimaryViewPublisher primaryViewPublisher,
                             DeviceConnectionRegistry connections,
                             ScreenOwnershipStore screenOwnership) {
        this.deployments = deployments;
        this.businessConfigs = businessConfigs;
        this.primaryViewPublisher = primaryViewPublisher;
        this.connections = connections;
        this.screenOwnership = screenOwnership;
    }

    /** 一台设备的下发结果。 */
    public record DeviceResult(String deviceId, String role, String status, String error) {
    }

    /** 部署前预检：一台设备会被如何处理（{@code willDeploy} / {@code willSkip}），以及为什么。 */
    public record PreflightDevice(String deviceId,
                                  String role,
                                  boolean online,
                                  boolean willDeploy,
                                  String blockingReason) {
    }

    /** 部署前预检汇总：不改任何状态，只回答"现在部署会怎样"。 */
    public record PreflightResult(String deploymentId,
                                  List<PreflightDevice> devices,
                                  int deployable,
                                  int blocked,
                                  List<String> blocks) {
    }

    /**
     * 部署前预检（M9）：不签发 token、不下发、不更新状态，只报告每台设备**现在**部署会怎样。
     *
     * <p>它把 M8 部署里那些"会失败"的分支提前摊开，作为 M9 验收标准"部署前能拿到阻塞提示"的落点：
     * 离线设备会 {@code skipped}（R17 不下发）、校验不过会 {@code failed}、有冻结计划的才在范围里。
     * 预检与 {@link #deploy} 共享同一套判据，因此预检说"会跳过"的设备，真正部署时一定跳过——</p>
     * <p>两者之间唯一可能改变结论的是设备在线状态与部署记录本身的漂移，这正是"预检"而非"预执行"
     * 的边界：预检是只读的，可以放心反复调用。</p>
     */
    public PreflightResult preflight(String deploymentId) {
        Optional<Deployment> found = deployments.find(deploymentId);
        if (found.isEmpty() || !found.get().isActive()) {
            throw new IllegalArgumentException("找不到仍然生效的部署: " + deploymentId);
        }
        Deployment deployment = found.get();
        List<PreflightDevice> devices = new java.util.ArrayList<>();
        List<String> blocks = new java.util.ArrayList<>();
        int deployable = 0, blocked = 0;

        for (String deviceId : deployment.deviceIds()) {
            Optional<Map<String, Object>> plan = deployment.planOf(deviceId);
            if (plan.isEmpty()) {
                continue;
            }
            DeviceRole role = roleOf(deployment, deviceId);
            boolean online = connections.isOnline(deviceId);
            if (!online) {
                String reason = "device_offline";
                devices.add(new PreflightDevice(deviceId, role.id(), false, false, reason));
                blocks.add(deviceId + ": " + reason);
                blocked++;
                continue;
            }
            devices.add(new PreflightDevice(deviceId, role.id(), true, true, null));
            deployable++;
        }

        return new PreflightResult(deploymentId, devices, deployable, blocked, blocks);
    }

    /** 一次部署动作的汇总结果。 */
    public record DeployResult(String deploymentId,
                               Map<String, DeviceResult> devices,
                               int online,
                               int offline,
                               int succeeded,
                               int failed) {
    }

    /**
     * 把部署记录下发到它涉及的每台设备。
     *
     * <p>幂等：对同一台设备重复调用会重新下发同一份冻结计划（换新 token、推同一界面）。
     * 已装成功的设备再调一次是"重推"，不是错误——这正是"上线后手动重试"想要的语义。</p>
     */
    public DeployResult deploy(String deploymentId) {
        Optional<Deployment> found = deployments.find(deploymentId);
        if (found.isEmpty() || !found.get().isActive()) {
            throw new IllegalArgumentException("找不到仍然生效的部署: " + deploymentId);
        }
        Deployment deployment = found.get();
        Map<String, DeviceResult> results = new LinkedHashMap<>();
        int online = 0, offline = 0, succeeded = 0, failed = 0;

        for (String deviceId : deployment.deviceIds()) {
            Optional<Map<String, Object>> plan = deployment.planOf(deviceId);
            if (plan.isEmpty()) {
                // "被分到计划"是下发的依据；没有计划说明这台设备不在本次部署范围
                continue;
            }
            DeviceRole role = roleOf(deployment, deviceId);
            if (!connections.isOnline(deviceId)) {
                deployments.updateDeviceStatus(deploymentId, deviceId, "skipped", "device_offline", null);
                results.put(deviceId, new DeviceResult(deviceId, role.id(), "skipped", "device_offline"));
                offline++;
                continue;
            }

            DeviceResult result = deployDevice(deployment, deviceId, role, plan.get());
            results.put(deviceId, result);
            online++;
            if ("ok".equals(result.status())) {
                succeeded++;
            } else {
                failed++;
            }
        }

        return new DeployResult(deploymentId, results, online, offline, succeeded, failed);
    }

    /** 下发单台设备。 */
    private DeviceResult deployDevice(Deployment deployment, String deviceId, DeviceRole role,
                                      Map<String, Object> plan) {
        BusinessConfig draft = ScenePlanCodec.scenesOf(plan);
        // 上报 token 的 flowKey 由 prepareForDeployment 按 scene.name（= 环节 key）填入，
        // 这里不额外传 flowKey（一台设备可能多个 scene/环节，逐个 scene 各自填自己的 key）。
        BusinessConfigService.Prepared prepared =
                businessConfigs.prepareForDeployment(deviceId, draft, deployment.id(), null);

        CompletableFuture<PlatformRequestService.Outcome> applied =
                businessConfigs.applyPrepared(deviceId, prepared);
        PlatformRequestService.Outcome outcome = await(applied);
        if (!outcome.ok()) {
            String error = outcome.error() == null ? "business.scenes.replace 下发失败" : outcome.error();
            deployments.updateDeviceStatus(deployment.id(), deviceId, "failed", error, null);
            log.warn("部署下发失败: deployment={}, device={}, error={}", deployment.id(), deviceId, error);
            return new DeviceResult(deviceId, role.id(), "failed", error);
        }

        // 装上成功 = 显示第一个界面并激活其规则（R16）。界面资源从冻结计划取（D3：不回读当前定义）。
        Optional<UiResource> initialUi = ScenePlanCodec.initialUiOf(plan, role);
        String sceneId = initialSceneIdOf(draft);
        if (initialUi.isPresent()) {
            Map<String, Object> section = new LinkedHashMap<>();
            section.put("sectionId", initialUi.get().key());
            section.put("sectionType", initialUi.get().template());
            section.put("fields", initialUi.get().fields() == null ? Map.of() : initialUi.get().fields());
            boolean sent = primaryViewPublisher.publishSection(deviceId, section, sceneId);
            if (!sent) {
                String error = "主视图下发失败（初始界面）";
                deployments.updateDeviceStatus(deployment.id(), deviceId, "failed", error,
                        prepared.config().toPersisted());
                log.warn("部署初始界面下发失败: deployment={}, device={}, ui={}, error={}",
                        deployment.id(), deviceId, initialUi.get().key(), error);
                return new DeviceResult(deviceId, role.id(), "failed", error);
            }
            Object initialFlow = plan.get("initialFlowKey");
            screenOwnership.assign(deviceId, new ScreenOwnershipStore.Ownership(
                    deployment.businessId(), deployment.id(), deployment.businessVersion(),
                    initialFlow == null ? "deployment" : String.valueOf(initialFlow),
                    "implicit@deploy", LocalDateTime.now()));
        }

        deployments.updateDeviceStatus(deployment.id(), deviceId, "ok", null, prepared.config().toPersisted());
        log.info("部署下发成功: deployment={}, device={}, role={}, sceneId={}, initialUi={}",
                deployment.id(), deviceId, role.id(), sceneId,
                initialUi.map(UiResource::key).orElse(null));
        return new DeviceResult(deviceId, role.id(), "ok", null);
    }

    /** 该设备在部署里扮演的槽位：本机 / 对端。 */
    private DeviceRole roleOf(Deployment deployment, String deviceId) {
        Object local = deployment.slotBindings().get("local");
        if (deviceId.equals(local == null ? null : String.valueOf(local))) {
            return DeviceRole.LOCAL;
        }
        return DeviceRole.TARGET;
    }

    /** 第一个 scene 的 id，作为初始界面激活的规则组（首个环节由平台激活，见 R21）。 */
    private String initialSceneIdOf(BusinessConfig config) {
        if (config.scenes().isEmpty()) {
            return null;
        }
        return config.scenes().get(0).id();
    }

    private PlatformRequestService.Outcome await(CompletableFuture<PlatformRequestService.Outcome> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return PlatformRequestService.Outcome.failure("timeout");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return PlatformRequestService.Outcome.failure("interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() != null ? e.getCause() : e;
            return PlatformRequestService.Outcome.failure(String.valueOf(cause.getMessage()));
        }
    }
}
