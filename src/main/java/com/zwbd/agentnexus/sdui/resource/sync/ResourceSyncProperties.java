package com.zwbd.agentnexus.sdui.resource.sync;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "sdui.resources")
public class ResourceSyncProperties {
    private String root = "upload-dir/sdui-resources";
    private long blockAckTimeoutMs = 5_000;
    private long stateTimeoutMs = 30_000;
    private long reconcileIntervalMs = 60_000;
    private int maxRecoveryAttempts = 5;
    private long leaseMs = 60_000;
}
