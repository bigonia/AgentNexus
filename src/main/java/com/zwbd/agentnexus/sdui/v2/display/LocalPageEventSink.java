package com.zwbd.agentnexus.sdui.v2.display;

import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import java.util.List;

@Component
@RequiredArgsConstructor
@Slf4j
public class LocalPageEventSink implements V2Contexts.EventSink {
    private final LocalPageService pages;
    private final DeviceTaskExecutor tasks;
    private final DeviceTenantScope tenants;
    @Override public List<String> names() { return List.of("display.page.state", "business.execution.failed"); }
    @Override public void onEvent(V2Contexts.EventContext context) {
        if (context.body() == null) return;
        if ("business.execution.failed".equals(context.name())) {
            log.warn("终端本地步骤失败: device={}, scene={}, step={}, action={}, error={}", context.deviceId(),
                    context.body().path("scene_id").asText(), context.body().path("step_index").asInt(),
                    context.body().path("action").asText(), context.body().path("error").asText());
            return;
        }
        pages.observed(context);
        tasks.execute(context.deviceId(), "display.page.state", () -> tenants.runWith(context.deviceId(), () -> pages.synchronizeView(context.deviceId())));
    }
}
