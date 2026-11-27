package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.TriggerKind;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 目录里的一条触发器 —— "这个环节从哪开始"的可路由形态。
 *
 * <p>它是 {@link com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry} 的**编译产物**，
 * 不是它的替身：{@code FlowEntry} 是用户配置的形态（只有名称与值），本类补齐了平台侧路由所需的
 * 全部信息（环节 key、挂在哪个界面、哪个交互点）。两者分开的理由是**部署即冻结**（D3）：
 * 运行时读的是本类在部署时固化的那一份，而不是回读当前定义重新求值——否则用户改了定义，
 * 已经在设备上跑着的部署会与平台侧的答案漂移。</p>
 *
 * <p>{@link #source()} 是运行记录里的"触发来源"一列（R18 六列之一），三种取值互不重叠：
 * 设备交互点（{@code button.pwr.long_press}）、外部方法名（{@code say}）、
 * 初始化触发（{@code initialization}）。</p>
 *
 * @param kind        触发器类型
 * @param flowKey     它开启的那个环节
 * @param name        仅 {@link TriggerKind#EXTERNAL}：对外方法名
 * @param ui          仅 {@link TriggerKind#DEVICE}：挂在哪个界面
 * @param interaction 仅 {@link TriggerKind#DEVICE}：哪个交互点
 * @param values      仅 {@link TriggerKind#EXTERNAL}：调用方要交的值，值名 → 契约类型
 */
public record TriggerEntry(TriggerKind kind,
                           String flowKey,
                           String name,
                           String ui,
                           String interaction,
                           Map<String, ValueType> values,
                           Map<String, String> valueDescriptions) {

    /** 初始化触发在运行记录里的来源描述（R21：用户在编辑器里看不到这个触发器）。 */
    public static final String SOURCE_INITIALIZATION = "initialization";

    public TriggerEntry {
        if (flowKey == null || flowKey.isBlank()) {
            throw new IllegalArgumentException("触发器必须属于某个环节");
        }
        flowKey = flowKey.trim();
        // 不用 Map.copyOf：它拒绝 null 值，而"契约名写错"必须保留为 null 让 M4 报出来
        values = values == null || values.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
        valueDescriptions = valueDescriptions == null || valueDescriptions.isEmpty()
                ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(valueDescriptions));
    }

    /** 设备触发器：挂在界面的某个交互点上，**没有值**（按键只是本地信号，业务模型 §3.1）。 */
    public static TriggerEntry device(String flowKey, String ui, String interaction) {
        return new TriggerEntry(TriggerKind.DEVICE, flowKey, null, ui, interaction, Map.of(), Map.of());
    }

    /** 外部触发器：一个对外方法名 + 调用方交进来的值。 */
    public static TriggerEntry external(String flowKey, String name, Map<String, ValueType> values) {
        return new TriggerEntry(TriggerKind.EXTERNAL, flowKey, name, null, null, values, Map.of());
    }

    public static TriggerEntry external(String flowKey, String name, Map<String, ValueType> values,
                                        Map<String, String> descriptions) {
        return new TriggerEntry(TriggerKind.EXTERNAL, flowKey, name, null, null, values, descriptions);
    }

    /** 显式初始化入口：没有设备交互点，也没有对外方法名。 */
    public static TriggerEntry initialization(String flowKey) {
        return new TriggerEntry(TriggerKind.INITIALIZATION, flowKey, null, null, null, Map.of(), Map.of());
    }

    public static TriggerEntry fromEntry(String flowKey, FlowEntry entry) {
        if (entry.isInitialization()) {
            return initialization(flowKey);
        }
        return entry.isExternal()
                ? external(flowKey, entry.name(), entry.valueTypes(), entry.valueDescriptions())
                : device(flowKey, entry.ui(), entry.interaction());
    }

    /** 是否是显式初始化入口。 */
    public boolean isInitialization() {
        return kind == TriggerKind.INITIALIZATION;
    }

    public boolean isExternal() {
        return kind == TriggerKind.EXTERNAL;
    }

    public boolean isDevice() {
        return kind == TriggerKind.DEVICE;
    }

    /**
     * 运行记录里的"触发来源"。
     *
     * <p>外部触发器用**方法名**（调用方看到的就是它）；设备触发器用**交互点**而不是界面，
     * 因为同一个交互点可以长在不同界面上，而"用户在哪个界面按了哪个键"才是排查时想知道的。</p>
     */
    public String source() {
        if (isInitialization()) {
            return SOURCE_INITIALIZATION;
        }
        return isExternal() ? name : interaction;
    }

    /**
     * 路由键的可读形态，只用于日志与错误信息。
     *
     * <p>真正的路由键是"触发器名称 + 设备 token"，token 在调用方手里，因此这里只拼出前半截。</p>
     */
    public String describe() {
        if (isInitialization()) {
            return SOURCE_INITIALIZATION + " → " + flowKey;
        }
        if (isExternal()) {
            return name + " → " + flowKey;
        }
        return ui + "#" + interaction + " → " + flowKey;
    }
}
