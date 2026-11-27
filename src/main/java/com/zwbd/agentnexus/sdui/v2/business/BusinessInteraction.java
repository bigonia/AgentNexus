package com.zwbd.agentnexus.sdui.v2.business;

import java.time.Instant;

/**
 * 一次业务交互上报（平台侧领域事件）。
 *
 * <p>01_INTERACTION_MODEL.md §4：终端触发 {@code platform.interaction.report(token)} 时只上报
 * {@code device_id + token}；"平台根据设备和 token 恢复业务上下文、维护业务状态并决定后续操作"。</p>
 *
 * <p>触发源与部署身份均由平台从 token 注册表还原，终端只提交设备 ID 与 token。</p>
 */
public record BusinessInteraction(String deviceId, String token, String triggerId,
                                  String deploymentId, String flowKey,
                                  Instant receivedAt) {
}
