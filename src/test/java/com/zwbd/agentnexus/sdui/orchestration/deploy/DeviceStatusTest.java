package com.zwbd.agentnexus.sdui.orchestration.deploy;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeviceStatusTest {

    @Test
    void appliedConfigIsDeeplySnapshottedAndImmutable() {
        List<Object> scenes = new ArrayList<>();
        Map<String, Object> scene = new LinkedHashMap<>();
        scene.put("id", "scene-1");
        scenes.add(scene);
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("scenes", scenes);

        DeviceStatus status = new DeviceStatus(DeviceDeploymentState.OK, null, source);
        scene.put("id", "mutated");
        scenes.add(Map.of("id", "scene-2"));
        source.put("newField", true);

        Map<?, ?> capturedScene = (Map<?, ?>) ((List<?>) status.appliedConfig().get("scenes")).get(0);
        assertThat(capturedScene.get("id")).isEqualTo("scene-1");
        assertThat(status.appliedConfig()).doesNotContainKey("newField");
        assertThatThrownBy(() -> ((List<Object>) status.appliedConfig().get("scenes")).add(Map.of()))
                .isInstanceOf(UnsupportedOperationException.class);
        assertThatThrownBy(() -> ((Map<String, Object>) capturedScene).put("id", "mutated"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void rejectsNonJsonValuesInAppliedConfig() {
        assertThatThrownBy(() -> new DeviceStatus(DeviceDeploymentState.OK, null,
                Map.of("unsupported", new Object())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("not JSON-compatible");
    }
}
