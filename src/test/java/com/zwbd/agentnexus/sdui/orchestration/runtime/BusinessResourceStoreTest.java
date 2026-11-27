package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.contract.FlowRuntimePorts.AudioPayload;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.assertj.core.api.Assertions.assertThat;

class BusinessResourceStoreTest {
    @TempDir Path directory;

    @Test
    void restoresSameInvocationProductWithoutLeakingAcrossCallsDevicesOrDeployments() {
        var store = new BusinessResourceStore(directory);
        var capture = InvocationScope.shared("record-A", "deployment", store);
        capture.put("recording", new RecordingProduct(new AudioPayload(new byte[]{1, 2}, 16000, 1, 16), "你好", null));
        assertThat(InvocationScope.shared("record-B", "deployment", store).get("recording")).isEmpty();
        var restored = InvocationScope.shared("record-A", "deployment", new BusinessResourceStore(directory));
        var result = (RecordingProduct) restored.get("recording").orElseThrow();
        assertThat(result.audio().pcm()).containsExactly((byte) 1, (byte) 2);
        assertThat(result.audio().sampleRate()).isEqualTo(16000);
        assertThat(result.text()).isEqualTo("你好");
        assertThat(InvocationScope.shared("record-A", "another-deployment", store).snapshot()).isEmpty();
    }
}
