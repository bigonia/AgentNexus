package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.plan.FrozenScenePlan;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolves fixed library inputs and checks the device that will actually consume them. */
@Service
@RequiredArgsConstructor
public class BusinessMaterialService {
    private final SduiResourceRepository resources;
    private final DeviceResourceService devices;
    private final CapabilityRegistryV2 capabilities;
    private final BusinessDeploymentStore deployments;
    private final LightSequenceResourceService lightSequences;

    public void assertCatalogRemovable(String resourceId) {
        if (deployments.active().stream().anyMatch(deployment -> references(deployment.businessSnapshot(), resourceId))) {
            throw new IllegalArgumentException("素材仍被已部署业务引用，请先卸载相关业务");
        }
    }

    private static boolean references(Object value, String resourceId) {
        if (value instanceof Map<?, ?> map) {
            if ("catalog".equals(map.get("source")) && resourceId.equals(map.get("resourceId"))) return true;
            return map.values().stream().anyMatch(item -> references(item, resourceId));
        }
        return value instanceof List<?> list && list.stream().anyMatch(item -> references(item, resourceId));
    }

    public ValueArgument.Catalog resolve(ValueArgument.Catalog input, String expectedType, boolean metadata) {
        if (metadata != input.metadata() || metadata && !List.of("title", "artist").contains(input.field())) {
            throw new IllegalArgumentException(metadata ? "请选择素材标题或作者" : "此处需要素材内容，不能选择素材信息");
        }
        var resource = resources.findById(input.resourceId())
                .orElseThrow(() -> new IllegalArgumentException("素材不存在，请重新选择"));
        if (expectedType != null && !("image".equals(expectedType) ? com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec.isImage(resource.getType()) : expectedType.equals(resource.getType()))) {
            throw new IllegalArgumentException("素材类型不匹配，请选择" + ("pcm_s16le".equals(expectedType) ? "音频" : "图片"));
        }
        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("sha256", resource.getSha256());
        frozen.put("type", resource.getType());
        frozen.put("size", resource.getSize());
        frozen.put("title", resource.getTitle());
        frozen.put("artist", resource.getArtist() == null ? "" : resource.getArtist());
        return new ValueArgument.Catalog(resource.getId(), input.field(), frozen);
    }

    public static String contentType(FlowStep step, String parameter) {
        if ("audio.play".equals(step.action()) && List.of("source", "audio").contains(parameter)) return "pcm_s16le";
        if ("image.show".equals(step.action()) && "image".equals(parameter)) return "image";
        if ("light.sequence".equals(step.action()) && "resource".equals(parameter)) return "rgb_sequence";
        throw new IllegalArgumentException("这个动作参数不支持素材库输入");
    }

    /** Never accepts a hash or metadata supplied by the editor as deployment facts. */
    public BusinessDefinition freeze(BusinessDefinition definition) {
        // 灯效先折叠成资源：固定引用的作品变成 rgb_sequence，编译期才有机会下沉到本地消费。
        definition = lightSequences.materialize(definition);
        definition.flows().stream().flatMap(flow -> flow.steps().stream())
                .flatMap(step -> java.util.stream.Stream.concat(step.with().values().stream(), step.bind().values().stream()))
                .filter(ValueArgument.Catalog.class::isInstance).map(ValueArgument.Catalog.class::cast)
                .map(ValueArgument.Catalog::resourceId).distinct().sorted().forEach(id -> resources.findByIdForUpdate(id)
                        .orElseThrow(() -> new IllegalArgumentException("素材不存在，请重新选择")));
        return definition.withFlows(definition.flows().stream().map(flow -> new Flow(flow.key(), flow.entry(),
                flow.steps().stream().map(step -> {
                    Map<String, ValueArgument> with = new LinkedHashMap<>(step.with());
                    with.replaceAll((name, value) -> value instanceof ValueArgument.Catalog input
                            ? resolve(input, contentType(step, name), false) : value);
                    Map<String, ValueArgument> bind = new LinkedHashMap<>(step.bind());
                    bind.replaceAll((name, value) -> value instanceof ValueArgument.Catalog input
                            ? resolve(input, null, true) : value);
                    return step.withParameters(with).withUi(step.ui(), bind);
                }).toList())).toList());
    }

    public void assertReady(String deviceId, ValueArgument.Catalog input) {
        if (input.metadata()) throw new IllegalArgumentException("此处需要素材内容，不能选择素材信息");
        Object hash = input.frozen().get("sha256"), type = input.frozen().get("type"), size = input.frozen().get("size");
        if (!(hash instanceof String sha256) || !sha256.matches("[0-9a-f]{64}") || !(size instanceof Number bytes)
                || !List.of("pcm_s16le", "png", "jpeg", "rgb_sequence").contains(type)) {
            throw new IllegalArgumentException("素材尚未冻结，请重新部署");
        }
        var schema = capabilities.schemaFor(deviceId).orElse(null);
        boolean localConsume = schema != null && schema.action("resource.consume") != null
                && schema.action("resource.consume").usableInBinding();
        if ("rgb_sequence".equals(type)) {
            // 灯效资源只经本地消费；设备不支持时步骤留在平台走 creationId，不要求同步这份资源。
            if (!localConsume) throw new IllegalArgumentException("设备不支持本地灯效资源消费");
        } else {
            String command = "pcm_s16le".equals(type) ? V2Names.AUDIO_RESOURCE_PLAY : V2Names.DISPLAY_RESOURCE_SHOW;
            String event = "pcm_s16le".equals(type) ? V2Names.AUDIO_RESOURCE_STATE_EVENT : V2Names.DISPLAY_RESOURCE_STATE_EVENT;
            if (!localConsume && (schema == null || schema.action(command) == null || !schema.action(command).usableInRequest()
                    || schema.events() == null || !schema.events().contains(event))) {
                throw new IllegalArgumentException("设备不支持本地素材" + ("pcm_s16le".equals(type) ? "播放" : "显示"));
            }
        }
        if (!localConsume && "pcm_s16le".equals(type) && (schema.action(V2Names.AUDIO_RESOURCE_STOP) == null
                || !schema.action(V2Names.AUDIO_RESOURCE_STOP).usableInRequest())) {
            throw new IllegalArgumentException("设备不支持停止本地音频，无法安全中断素材播放");
        }
        var snapshot = devices.snapshot(deviceId);
        if (!snapshot.supported()) throw new IllegalArgumentException("设备未声明 SD 存储支持");
        if (!snapshot.snapshotValid()) throw new IllegalArgumentException("设备素材清单尚未确认，请刷新设备资源后重试");
        if (snapshot.items().stream().noneMatch(item -> sha256.equals(item.sha256()) && type.equals(item.type())
                && bytes.longValue() == item.size() && !item.metadataMismatch())) {
            throw new IllegalArgumentException("素材“" + input.frozen().get("title") + "”尚未同步到设备，请先同步素材");
        }
    }

    public record Dependency(String deviceId, String flowKey, int stepIndex, String parameter,
                             ValueArgument.Catalog input) { }

    /** Shared routing for preparation and install checks, including mirrored remote steps. */
    public List<Dependency> dependencies(Map<String, FrozenScenePlan> plans, DeviceBindings bindings) {
        List<Dependency> result = new java.util.ArrayList<>();
        for (var source : plans.entrySet()) {
            for (var scene : source.getValue().scenes()) for (var binding : scene.bindings()) {
                for (int index = 0; index < binding.responses().size(); index++) {
                    var response = binding.responses().get(index);
                    if (response.resource() != null)
                        result.add(new Dependency(source.getKey(), scene.name(), index, "resource", response.resource()));
                }
            }
            for (var planned : source.getValue().platformSteps()) {
                FlowStep step = planned.step();
                List<String> consumers = step.target() == DeviceRole.LOCAL ? List.of(source.getKey())
                        : step.target() == DeviceRole.TARGET ? source.getKey().equals(bindings.local())
                        ? bindings.targets() : List.of(bindings.local()) : List.of();
                for (String consumer : consumers) {
                    step.with().forEach((parameter, value) -> {
                        if (value instanceof ValueArgument.Catalog input) {
                            result.add(new Dependency(consumer, planned.flowKey(), planned.stepIndex(), parameter, input));
                        }
                    });
                }
            }
        }
        return List.copyOf(result);
    }

    public String readinessError(Map<String, FrozenScenePlan> plans, DeviceBindings bindings, String deviceId) {
        for (Dependency dependency : dependencies(plans, bindings)) {
            if (!dependency.deviceId().equals(deviceId)) continue;
            try { assertReady(deviceId, dependency.input()); }
            catch (IllegalArgumentException error) {
                return "环节 " + dependency.flowKey() + " 第 " + (dependency.stepIndex() + 1) + " 步：" + error.getMessage();
            }
        }
        return null;
    }
}
