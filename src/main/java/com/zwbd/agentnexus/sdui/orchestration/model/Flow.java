package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一个环节（{@code flows[]} 的一项）：**触发器 + 一条有序步骤列表**。
 *
 * <p>环节之间**并列或接力，互不调用**；环节内部**只有一条有序列表**——
 * 没有分支、没有跳转、没有依赖、没有循环（业务模型 §5.2）。旧的 {@code edges} 与图校验
 * 因此整体移除（§3.2 / R1）。</p>
 *
 * <p>**每个环节都要声明"屏幕上是什么"**（R15），但这不是一个存储字段：设备触发器的屏幕就是
 * {@link FlowEntry#ui()}，之后由 {@link FlowStep#ACTION_UI_SHOW} 步骤改变；**沿用当前**即"没有
 * 切屏步骤"，由编译期解决（业务模型 §15.8）。所以环节头部那个 {@code [沿用当前]}
 * 控件不会在配置里留下字段。</p>
 *
 * @param key   环节 key，业务内唯一；也是外部触发器值的引用名前缀（{@code @<key>.<值名>}）
 * @param entry 入口；草稿可为空，但校验时必须配置显式触发器
 * @param steps 有序步骤列表，数组顺序即执行顺序
 */
public record Flow(String key, FlowEntry entry, List<FlowStep> steps) {

    public Flow {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("环节 key 不能为空");
        }
        key = key.trim();
        steps = steps == null ? List.of() : ModelCollections.immutable(steps);
    }

    public static Flow of(String key, FlowEntry entry, List<FlowStep> steps) {
        return new Flow(key, entry, steps);
    }

    /** 是否显式配置初始化触发器。 */
    public boolean isInitialization() {
        return entry != null && entry.isInitialization();
    }

    /** 纯平台环节：没有任何设备侧步骤，因此**可以完全没有界面**（R15）。 */
    public boolean isPlatformOnly() {
        return steps.stream().noneMatch(FlowStep::isDeviceStep);
    }

    /** 本环节用到的目标槽位。 */
    public Set<DeviceRole> deviceTargets() {
        Set<DeviceRole> targets = new LinkedHashSet<>();
        steps.forEach(step -> {
            if (step.target() != null) {
                targets.add(step.target());
            }
        });
        return targets;
    }

    /** 本环节引用到的界面 key（入口挂着的 + 步骤里要显示的）。 */
    public Set<String> referencedUis() {
        Set<String> keys = new LinkedHashSet<>();
        if (entry != null && entry.ui() != null && !entry.ui().isBlank()) {
            keys.add(entry.ui().trim());
        }
        steps.stream()
                .filter(FlowStep::isUiShow)
                .map(FlowStep::ui)
                .filter(ui -> ui != null && !ui.isBlank())
                .forEach(ui -> keys.add(ui.trim()));
        return keys;
    }

    /**
     * 平台隐含的续接位置：返回**第一个** {@link FlowStep#ACTION_PLATFORM_CALLBACK} 的下标，
     * 没有则返回 {@code -1}。
     *
     * <p>M5 的下沉判定就落在这里：截断点之前的下发终端、之后的留平台。</p>
     */
    public int callbackIndex() {
        for (int index = 0; index < steps.size(); index++) {
            if (steps.get(index).isCallback()) {
                return index;
            }
        }
        return -1;
    }

    /** 本环节所有步骤产出的引用名：引用名 → 产出它的步骤下标。供 M4 做"产出位置"校验（R26）。 */
    public Map<String, Integer> producedReferences() {
        Map<String, Integer> produced = new LinkedHashMap<>();
        for (int index = 0; index < steps.size(); index++) {
            for (ValueReference reference : steps.get(index).produces().values()) {
                produced.putIfAbsent(reference.name(), index);
            }
        }
        return produced;
    }
}
