package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.SdrResourceCodec;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceEntity;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.creation.CreationEntity;
import com.zwbd.agentnexus.sdui.resource.creation.CreationLibraryService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把固定引用的灯效作品折叠成可在终端本地消费的资源。
 *
 * <p>灯效作品以 {@code creationId} 引用，平台侧展开成 RGB 序列命令；要让终端在本地播放，
 * 就必须在冻结阶段把同一份内容编码成 {@code rgb_sequence} 资源，并在步骤上补一个
 * {@code resource} 参数。编译期据此把步骤下沉成 {@code resource.consume}；设备不支持时仍用
 * {@code creationId} 走平台路径，两条路共享同一份内容身份（sha256）。</p>
 */
@Service
@RequiredArgsConstructor
public class LightSequenceResourceService {

    private static final String TYPE = "rgb_sequence";

    private final CreationLibraryService creations;
    private final SduiResourceRepository resources;
    private final ResourceCatalogService catalog;

    public BusinessDefinition materialize(BusinessDefinition definition) {
        if (definition.flows().stream().flatMap(flow -> flow.steps().stream())
                .noneMatch(LightSequenceResourceService::isFixedLightSession)) {
            return definition;
        }
        return definition.withFlows(definition.flows().stream().map(flow -> new Flow(flow.key(), flow.entry(),
                flow.steps().stream().map(this::materializeStep).toList())).toList());
    }

    private static boolean isFixedLightSession(FlowStep step) {
        return "light.sequence".equals(step.action())
                && step.with().get("creationId") instanceof ValueArgument.Literal literal
                && literal.value() instanceof String id && !id.isBlank();
    }

    private FlowStep materializeStep(FlowStep step) {
        if (!isFixedLightSession(step)) return step;
        if (step.with().containsKey("resource")) return step; // 已冻结过，保持原样

        String creationId = (String) ((ValueArgument.Literal) step.with().get("creationId")).value();
        CreationEntity creation = creations.require(creationId);
        if (!"light_sequence".equals(creation.getKind())) return step;

        Map<String, Object> content = creation.getContent();
        int brightness = literalInt(step, "brightness", content, 100);
        int repeat = literalInt(step, "repeat", content, 1);
        String endAction = content.get("end_action") instanceof String text ? text : "hold";
        byte[] encoded = SdrResourceCodec.encodeRgbSequence(frames(content), brightness, repeat, endAction);

        String sha256 = sha256(encoded);
        String title = creation.getTitle() == null || creation.getTitle().isBlank() ? "灯效" : creation.getTitle();
        String resourceId = resources.findBySha256(sha256)
                .map(SduiResourceEntity::getId)
                .orElseGet(() -> create(encoded, title));

        Map<String, Object> frozen = new LinkedHashMap<>();
        frozen.put("sha256", sha256);
        frozen.put("type", TYPE);
        frozen.put("size", encoded.length);
        frozen.put("title", title);
        frozen.put("artist", "");
        Map<String, ValueArgument> with = new LinkedHashMap<>(step.with());
        // 参数不带字段名即为内容引用，和素材的 Catalog 语义一致。
        with.put("resource", new ValueArgument.Catalog(resourceId, null, frozen));
        return step.withParameters(with);
    }

    private String create(byte[] encoded, String title) {
        try {
            return catalog.create(TYPE, title, null, List.of(), new ByteArrayInputStream(encoded)).resource().id();
        } catch (java.io.IOException error) {
            throw new IllegalArgumentException("灯效资源写入失败", error);
        } catch (ResourceCatalogService.DuplicateResourceException duplicate) {
            return resources.findBySha256(sha256(encoded))
                    .map(SduiResourceEntity::getId)
                    .orElseThrow(() -> new IllegalStateException("灯效资源重复登记后无法读取"));
        }
    }

    private static int literalInt(FlowStep step, String name, Map<String, Object> content, int fallback) {
        if (step.with().get(name) instanceof ValueArgument.Literal literal && literal.value() instanceof Number number)
            return number.intValue();
        return content.get(name) instanceof Number number ? number.intValue() : fallback;
    }

    @SuppressWarnings("unchecked")
    private static List<?> frames(Map<String, Object> content) {
        Object frames = content.get("frames");
        if (!(frames instanceof List<?> list)) throw new IllegalArgumentException("灯效作品缺少帧数据");
        return list;
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException error) {
            throw new IllegalStateException(error);
        }
    }
}
