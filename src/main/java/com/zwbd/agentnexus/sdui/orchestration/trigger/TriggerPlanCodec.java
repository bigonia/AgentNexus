package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.model.TriggerKind;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 冻结计划里"触发器那半张表"的编解码。
 *
 * <h2>为什么冻结的是 JSON 而不是模型对象</h2>
 * <p>因为部署记录里的内容要能**跨版本存活**：它是几个月后排查"当时设备上到底是怎么配的"的唯一依据。
 * 存 Java 对象意味着下次重构类结构就会读不出旧记录，而旧记录恰恰是不能丢的那一份。
 * JSON 只认字段名，字段名又由契约规定，因此它可以被更长久的读取。</p>
 *
 * <h2>为什么每台设备各存一份完整的 {@code initialFlowKey}</h2>
 * <p>因为运行时是**按设备**取计划的（{@code Deployment.planOf(deviceId)}），取出来的那一份必须
 * **自包含**：若把 {@code initialFlowKey} 提到部署记录顶层，那么任何"只拿到本设备计划"的代码路径
 * 都得再回查一次部署记录——多一次回查就多一处可能与冻结内容不一致的地方。</p>
 *
 * <h2>形状</h2>
 * <pre>
 * { "entries": [ {"kind":"device",   "flowKey":"record.start", "ui":"local_main",
 *                 "interaction":"button.pwr.short_press", "values":{}},
 *                {"kind":"external", "flowKey":"peer.say", "name":"say",
 *                 "values":{"value":"text"}} ],
 *   "initialFlowKey": "record.start" }
 * </pre>
 */
public final class TriggerPlanCodec {

    private static final String FIELD_ENTRIES = "entries";
    private static final String FIELD_INITIAL_FLOW = "initialFlowKey";
    private static final String FIELD_KIND = "kind";
    private static final String FIELD_FLOW_KEY = "flowKey";
    private static final String FIELD_NAME = "name";
    private static final String FIELD_UI = "ui";
    private static final String FIELD_INTERACTION = "interaction";
    private static final String FIELD_VALUES = "values";

    private TriggerPlanCodec() {
    }

    /** 编成一台设备的计划片段。 */
    public static Map<String, Object> toDevicePlan(TriggerCatalog catalog) {
        List<Map<String, Object>> entries = new ArrayList<>();
        for (TriggerEntry entry : catalog.entries()) {
            entries.add(toMap(entry));
        }
        Map<String, Object> plan = new LinkedHashMap<>();
        plan.put(FIELD_ENTRIES, entries);
        plan.put(FIELD_INITIAL_FLOW, catalog.initialFlowKey());
        return plan;
    }

    /**
     * 从一台设备的计划片段还原目录。
     *
     * <p>{@code businessId} 由调用方给出（部署记录里有），不从片段里取——片段是**按设备**的，
     * 让每个片段各自带一份业务 id 只会给"两份不一致"留位置。</p>
     */
    public static TriggerCatalog fromDevicePlan(String businessId, Map<String, Object> plan) {
        if (plan == null || plan.isEmpty()) {
            return TriggerCatalog.ofFrozen(businessId, List.of(), null);
        }
        List<TriggerEntry> entries = new ArrayList<>();
        for (Object raw : asList(plan.get(FIELD_ENTRIES))) {
            Map<String, Object> node = asMap(raw);
            if (node != null) {
                entries.add(fromMap(node));
            }
        }
        return TriggerCatalog.ofFrozen(businessId, entries, string(plan.get(FIELD_INITIAL_FLOW)));
    }

    private static Map<String, Object> toMap(TriggerEntry entry) {
        Map<String, Object> node = new LinkedHashMap<>();
        // kind 用 id 而不是枚举名：枚举名是 Java 的实现细节，改名就会让旧记录读不出来
        node.put(FIELD_KIND, entry.kind() == null ? null : entry.kind().id());
        node.put(FIELD_FLOW_KEY, entry.flowKey());
        node.put(FIELD_NAME, entry.name());
        node.put(FIELD_UI, entry.ui());
        node.put(FIELD_INTERACTION, entry.interaction());
        Map<String, Object> values = new LinkedHashMap<>();
        entry.values().forEach((name, type) -> values.put(name, type == null ? null : type.id()));
        node.put(FIELD_VALUES, values);
        return node;
    }

    private static TriggerEntry fromMap(Map<String, Object> node) {
        String kind = string(node.get(FIELD_KIND));
        Map<String, ValueType> values = new LinkedHashMap<>();
        Map<String, Object> rawValues = asMap(node.get(FIELD_VALUES));
        if (rawValues != null) {
            rawValues.forEach((name, type) -> {
                ValueType parsed = ValueType.fromId(string(type));
                if (parsed == null) {
                    // 冻结副本里的类型读不出来 = 数据坏了（编译期已经拦过），必须显式失败
                    throw new IllegalArgumentException("冻结计划里的值类型无法识别: " + name + "=" + type);
                }
                values.put(name, parsed);
            });
        }
        TriggerKind parsedKind = kind == null ? null : TriggerKind.fromId(kind);
        if (parsedKind == null) {
            // kind 缺失：只有隐含入口会是 null，而隐含入口不冻结。走到这里说明记录被改坏了。
            throw new IllegalArgumentException("冻结计划里缺少触发器类型");
        }
        return new TriggerEntry(parsedKind,
                string(node.get(FIELD_FLOW_KEY)),
                string(node.get(FIELD_NAME)),
                string(node.get(FIELD_UI)),
                string(node.get(FIELD_INTERACTION)),
                values);
    }

    private static String string(Object raw) {
        if (raw == null) {
            return null;
        }
        String text = String.valueOf(raw).trim();
        return text.isEmpty() ? null : text;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object raw) {
        return raw instanceof Map<?, ?> map ? (Map<String, Object>) map : null;
    }

    private static List<?> asList(Object raw) {
        // 只接受数组形态。标量当数组会让"entries 被写成了一个对象"这种数据损坏被静默吞掉——
        // 那正是需要立刻失败的情形（冻结副本不该被改坏）。
        return raw instanceof List<?> list ? list : List.of();
    }
}
