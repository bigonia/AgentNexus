package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.DeviceBindingsJsonConverter;
import com.zwbd.agentnexus.sdui.orchestration.entity.DeviceStatusesJsonConverter;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceDeploymentState;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceStatus;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeviceDeploymentJsonConverterTest {

    @Test
    void persistsTypedBindingsAndStatusesAsTheirEstablishedJsonDocuments() {
        DeviceBindingsJsonConverter bindingsConverter = new DeviceBindingsJsonConverter();
        String bindingsJson = bindingsConverter.convertToDatabaseColumn(
                new DeviceBindings("device-1", null));
        assertThat(bindingsJson).contains("\"local\":\"device-1\"").contains("\"targets\":[]");
        assertThat(bindingsConverter.convertToEntityAttribute(bindingsJson))
                .isEqualTo(new DeviceBindings("device-1", null));

        DeviceStatusesJsonConverter statusesConverter = new DeviceStatusesJsonConverter();
        Map<String, DeviceStatus> statuses = Map.of("device-1",
                new DeviceStatus(DeviceDeploymentState.OK,
                        null, Map.of("scenes", List.of(Map.of("id", "scene-1")))));
        String statusesJson = statusesConverter.convertToDatabaseColumn(statuses);
        assertThat(statusesJson).contains("\"status\":\"ok\"").contains("\"appliedConfig\"");
        assertThat(statusesConverter.convertToEntityAttribute(statusesJson)).isEqualTo(statuses);
    }

    @Test
    void rejectsMalformedTypedDeploymentDocumentsInsteadOfSilentlyErasingThem() {
        assertThatThrownBy(() -> new DeviceBindingsJsonConverter().convertToEntityAttribute("{"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> new DeviceStatusesJsonConverter().convertToEntityAttribute("{"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsNullRootAndInvalidDeviceStatusEntriesOnReadAndWrite() {
        DeviceStatusesJsonConverter converter = new DeviceStatusesJsonConverter();
        assertThatThrownBy(() -> converter.convertToEntityAttribute("null"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> converter.convertToEntityAttribute("{\"\":{\"status\":\"ok\"}}"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> converter.convertToEntityAttribute("{\"device-1\":null}"))
                .isInstanceOf(IllegalStateException.class);

        Map<String, DeviceStatus> invalid = new LinkedHashMap<>();
        invalid.put("device-1", null);
        assertThatThrownBy(() -> converter.convertToDatabaseColumn(invalid))
                .isInstanceOf(IllegalArgumentException.class);
        Map<String, DeviceStatus> blankKey = new LinkedHashMap<>();
        blankKey.put(" ", new DeviceStatus(DeviceDeploymentState.OK, null, null));
        assertThatThrownBy(() -> converter.convertToDatabaseColumn(blankKey))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void persistsAndRestoresPerDeviceUninstallLifecycleStates() {
        DeviceStatusesJsonConverter converter = new DeviceStatusesJsonConverter();
        Map<String, DeviceStatus> statuses = Map.of(
                "device-installing", new DeviceStatus(DeviceDeploymentState.INSTALLING, null, null),
                "device-pending", new DeviceStatus(DeviceDeploymentState.UNINSTALL_PENDING, null, null),
                "device-done", new DeviceStatus(DeviceDeploymentState.UNINSTALLED, null, null),
                "device-failed", new DeviceStatus(DeviceDeploymentState.UNINSTALL_FAILED,
                        "unsupported_business_reset", null),
                "device-offline", new DeviceStatus(DeviceDeploymentState.UNINSTALL_SKIPPED,
                        "device_offline", null));

        String json = converter.convertToDatabaseColumn(statuses);
        Map<String, DeviceStatus> restored = converter.convertToEntityAttribute(json);

        assertThat(restored).isEqualTo(statuses);
        assertThat(json).contains("installing", "uninstall_pending", "uninstalled",
                "uninstall_failed", "uninstall_skipped");
    }

    @Test
    void normalizesBindingIdsAndRejectsNullBindingDocument() {
        DeviceBindingsJsonConverter converter = new DeviceBindingsJsonConverter();
        String json = converter.convertToDatabaseColumn(new DeviceBindings(" device-1 ", null));
        assertThat(json).contains("\"local\":\"device-1\"");
        assertThat(converter.convertToEntityAttribute(json)).isEqualTo(new DeviceBindings("device-1", null));
        assertThatThrownBy(() -> converter.convertToEntityAttribute("null"))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> converter.convertToDatabaseColumn(new DeviceBindings(" ", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
