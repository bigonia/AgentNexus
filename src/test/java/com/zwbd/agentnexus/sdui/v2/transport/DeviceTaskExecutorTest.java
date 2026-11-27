package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.V2ProtocolProperties;
import org.junit.jupiter.api.Test;
import java.util.concurrent.TimeUnit;
import static org.assertj.core.api.Assertions.assertThat;

class DeviceTaskExecutorTest {
    @Test
    void recoveryCanSubmitNestedWorkForSameDeviceWithoutDeadlockingItsLane() throws Exception {
        var tasks = new DeviceTaskExecutor(new V2ProtocolProperties());
        try {
            var result = tasks.submit("device", "recovery", () ->
                    tasks.submit("device", "configuration", () -> 42).join());
            assertThat(result.get(2, TimeUnit.SECONDS)).isEqualTo(42);
        } finally { tasks.shutdown(); }
    }
}
