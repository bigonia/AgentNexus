package com.zwbd.agentnexus.sdui.v2.business;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Frozen deployment pages and rules; the device-wide wire revision is assigned on each install. */
public record BusinessConfig(String deviceId, long configVersion, List<BusinessScene> scenes,
                             List<BusinessPage> pages, String initialPageId) {

    public BusinessConfig(String deviceId, long configVersion, List<BusinessScene> scenes) {
        this(deviceId, configVersion, scenes, List.of(), null);
    }

    public BusinessConfig {
        scenes = scenes == null ? List.of() : List.copyOf(scenes);
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    /**
     * 单规则组的便捷形态。
     *
     * <p>供 {@code /validate} 这类只关心"这段绑定能不能被接受"的调试入口使用，不参与下发。</p>
     */
    public static BusinessConfig ofScene(String deviceId, String sceneId, List<TriggerBinding> bindings) {
        return new BusinessConfig(deviceId, 0L, List.of(new BusinessScene(sceneId, bindings)));
    }

    public static BusinessConfig empty(String deviceId, long configVersion) {
        return new BusinessConfig(deviceId, configVersion, List.of());
    }

    /**
     * 是否"没有任何绑定"。
     *
     * <p>注意与"没有规则组"不是一回事：{@code {"scenes":[]}} 与
     * {@code {"scenes":[{"id":"x","bindings":[]}]}} 都会让终端进入无规则状态，但后者占一个 scene
     * 名额。判断"有无活动业务"用绑定数，判断"能否跳过下发校验"也用绑定数（空配置没有动作可校验）。</p>
     */
    public boolean isEmpty() {
        return pages.isEmpty() && scenes.stream().allMatch(BusinessScene::isEmpty);
    }

    public boolean hasNoScenes() {
        return scenes.isEmpty();
    }

    public int bindingCount() {
        return scenes.stream().mapToInt(scene -> scene.bindings().size()).sum();
    }

    public int responseCount() {
        return scenes.stream()
                .flatMap(scene -> scene.bindings().stream())
                .mapToInt(binding -> binding.responses().size())
                .sum();
    }

    /**
     * 扁平化的绑定视图（跨全部规则组）。
     *
     * <p>查找类需求（按下发 token 反查绑定）不需要知道绑定属于哪个规则组，因此保留这个视图，
     * 让既有调用方不必都改成两级遍历。**写入路径一律走 {@link #scenes()}** —— 扁平视图无法表达
     * 归属，拿它重建配置会丢掉分组。</p>
     */
    public List<TriggerBinding> triggers() {
        return scenes.stream().flatMap(scene -> scene.bindings().stream()).toList();
    }

    public BusinessScene findScene(String sceneId) {
        if (sceneId == null) {
            return null;
        }
        return scenes.stream().filter(scene -> sceneId.equals(scene.id())).findFirst().orElse(null);
    }

    public boolean hasScene(String sceneId) {
        return findScene(sceneId) != null;
    }

    public TriggerBinding findBinding(String triggerId) {
        return triggers().stream()
                .filter(binding -> binding.triggerId().equals(triggerId))
                .findFirst()
                .orElse(null);
    }

    /** 按云端 Trigger token 查找绑定。 */
    public TriggerBinding findBindingByToken(String token) {
        if (token == null) {
            return null;
        }
        return triggers().stream()
                .filter(TriggerBinding::isPlatformTrigger)
                .filter(binding -> token.equals(binding.token()))
                .findFirst()
                .orElse(null);
    }

    /** 该云端 token 所属的规则组 id；找不到或非云端 token 时返回 {@code null}。 */
    public String sceneIdOfToken(String token) {
        if (token == null) {
            return null;
        }
        for (BusinessScene scene : scenes) {
            for (TriggerBinding binding : scene.bindings()) {
                if (binding.isPlatformTrigger() && token.equals(binding.token())) {
                    return scene.id();
                }
            }
        }
        return null;
    }

    /** 替换规则组列表，用于准备阶段注入 token。 */
    public BusinessConfig withScenes(List<BusinessScene> newScenes) {
        return new BusinessConfig(deviceId, configVersion, newScenes, pages, initialPageId);
    }

    public BusinessConfig withVersion(long newVersion) {
        return new BusinessConfig(deviceId, newVersion, scenes, pages, initialPageId);
    }

    /**
     * 从**部署记录**里固化的形态还原完整配置。
     *
     * <p>这是"平台重启后设备重连，把配置原样推回去"的入口。它必须还原**当时那一份**（含冻结的
     * token），而不是按当前能力 Schema 重新准备一份：设备侧的本地响应序列在部署那一刻就已生效，
     * 重新准备会签发新 token，与设备手里的那份对不上，结果是"配置推回去了但按键不响应"。
     * 因此本方法只做形态转换，不签发任何 token、不改动任何字段。</p>
     *
     * @param persisted {@code {configVersion?, scenes:[{id,name,bindings:[...]}]}}；
     *                  {@code configVersion} 缺失时取 {@code 0}（旧记录，只影响日志对照）
     */
    public static BusinessConfig fromPersisted(String deviceId, Map<String, Object> persisted) {
        if (persisted == null) {
            return empty(deviceId, 0L);
        }
        List<BusinessScene> scenes = new ArrayList<>();
        if (persisted.get("scenes") instanceof List<?> list) {
            for (Object item : list) {
                BusinessScene scene = item instanceof Map<?, ?> raw
                        ? BusinessScene.fromPersisted(asMap(raw)) : null;
                if (scene != null) {
                    scenes.add(scene);
                }
            }
        }
        Object version = persisted.get("configVersion");
        long restoredVersion = version instanceof Number number ? number.longValue() : 0L;
        List<BusinessPage> pages = new ArrayList<>();
        if (persisted.get("pages") instanceof List<?> list) for (Object item : list) {
            if (item instanceof Map<?, ?> page) pages.add(BusinessPage.fromPersisted(asMap(page)));
        }
        return new BusinessConfig(deviceId, restoredVersion, scenes, pages, (String) persisted.get("initial_page_id"));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Map<?, ?> raw) {
        return (Map<String, Object>) raw;
    }

    /**
     * 无实例身份的场景 body。不含 {@code deviceId}，也不含 {@code configVersion}。
     *
     * <p>终端需要"校验并暂存新配置 → 暂停分发 → 等待当前序列结束 → 原子替换"（01§6.2），
     * 因此 body 是完整快照而非增量。</p>
     */
    public Map<String, Object> toWireBody() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("revision", "p_" + java.util.UUID.randomUUID().toString().replace("-", ""));
        body.put("pages", pages.stream().map(BusinessPage::toWire).toList());
        if (initialPageId != null) body.put("initial_page_id", initialPageId);
        body.put("scenes", scenes.stream().map(BusinessScene::toWire).toList());
        return body;
    }

    /** 实际下发成功的完整快照，包含平台侧版本与已签发的 token。 */
    public Map<String, Object> toPersisted() {
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("configVersion", configVersion);
        persisted.put("pages", pages.stream().map(BusinessPage::toPersisted).toList());
        if (initialPageId != null) persisted.put("initial_page_id", initialPageId);
        persisted.put("scenes", scenes.stream().map(BusinessScene::toPersisted).toList());
        return persisted;
    }
}
