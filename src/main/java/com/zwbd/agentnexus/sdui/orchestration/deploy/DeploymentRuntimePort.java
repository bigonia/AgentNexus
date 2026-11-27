package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/** Runtime operations required by deployment orchestration, implemented by the active SDUI protocol adapter. */
public interface DeploymentRuntimePort {

    boolean isOnline(String deviceId);

    /** Applies the immutable plan snapshot; protocol-specific decoding belongs to the runtime adapter. */
    CompletableFuture<ApplyResult> apply(String deviceId, FrozenScenePlan frozenPlan, String deploymentId);

    /** Clear stale in-memory state for one deployment instance on an offline device. */
    void deactivateBusiness(String deviceId, String deploymentId);

    /** Remove one installed instance without resetting other businesses on the terminal. */
    CompletableFuture<ResetResult> uninstallInstance(String deviceId, String deploymentId);

    /** Apply the full terminal-side primary and instance order. */
    CompletableFuture<ResetResult> setInstanceOrder(String deviceId, String primaryInstanceId,
                                                    java.util.List<String> instanceOrder);

    /** Clear terminal business state while preserving other deployments' external credentials. */
    CompletableFuture<ResetResult> resetBusiness(String deviceId);

    boolean publishInitialView(String deviceId, Map<String, Object> section, String sceneId);

    /** Restore the platform-owned device page after an uninstall has been acknowledged. */
    boolean publishDeviceDefaultView(String deviceId);

    void assignScreenOwnership(String deviceId, String businessId, String deploymentId,
                               String flowKey, String triggerSource);

    /** Execute the frozen explicit initialization trigger for one platform event. */
    void executeInitialization(DeploymentSnapshot deployment, String deviceId);

    record ApplyResult(boolean ok, String error, Map<String, Object> persistedConfig) { }
    record ResetResult(boolean ok, String error) { }
}
