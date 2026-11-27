package com.zwbd.agentnexus.sdui.orchestration.contract;

/** Ready 后按设备恢复活动部署；返回 false 表示设备没有活动部署。 */
public interface DeviceDeploymentRecovery {
    boolean recover(String deviceId);
}
