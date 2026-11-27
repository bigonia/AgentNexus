package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.TriggerKind;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 一份业务定义编译出来的**触发器目录** —— 把"环节从哪开始"变成一张可路由的表。
 *
 * <h2>为什么要有这一层，而不是每次现查定义</h2>
 * <p>因为运行时**不能查当前定义**。D3 说"部署即冻结"：设备已经按当时那份配置在跑了，
 * 若平台在收到一次外部调用时回读当前的 {@code BusinessDefinition} 去找同名触发器，
 * 那么用户一保存新版本，平台就会把调用路由到**设备上并不存在**的环节上——现象是"点了没反应，日志里还写着成功"。
 * 因此本类的职责是"编译一次、冻结进部署记录"，运行时只读那份冻结副本。</p>
 *
 * <h2>唯一性只在两处，且各有理由</h2>
 * <ul>
 *   <li><b>外部方法名</b>全局唯一（整个业务内）：它是路由键的一半，同名就无法判断该进哪个环节。
 *       跨业务重名不是问题——路由键的另一半是设备 token，token 已经确定了是哪个业务实例。</li>
 *   <li><b>设备交互点</b>按 {@code (界面, 交互点)} 唯一：业务模型 §5.1 规定规则内嵌在 UI 里、
 *       一条规则不得被两个 UI 共享，同一个交互点在同一界面上自然只能有一条规则。
 *       **同一个交互点长在不同界面上是允许的**——R11 已裁决"规则与 UI 成对切换，语义天然按 UI 区分"。</li>
 * </ul>
 *
 * <p>本类只查这三件事：名称重复、交互点重复、触发器引用的界面是否存在。
 * 引用能否解析、类型是否匹配、额度是否够、对端是否绑定，全部归 M4——那些校验要读步骤与参数，
 * 不属于"触发器目录"的职责。把两处校验混在一起，会让错误提示的归属变得含混。</p>
 */
public final class TriggerCatalog {

    private final String businessId;
    private final List<TriggerEntry> entries;
    private final String initializationFlowKey;

    private TriggerCatalog(String businessId, List<TriggerEntry> entries, String initializationFlowKey) {
        this.businessId = businessId;
        this.entries = List.copyOf(entries);
        this.initializationFlowKey = initializationFlowKey;
    }

    /**
     * 编译结果：目录 + 问题清单。有问题时目录仍可用（便于一次报全），但**不应被冻结**。
     *
     * <p>问题形状是共享的 {@link ConfigProblem}（位置 + 期望 + 实际 + 怎么改，M4.5）：
     * "触发器目录编不出来"与"某个参数格类型不对"在编辑器里必须能被同样地处理和定位，
     * 各长一套形状会让前端写两遍跳转逻辑。</p>
     */
    public record Compilation(TriggerCatalog catalog, List<ConfigProblem> problems) {

        public boolean ok() {
            return problems.isEmpty();
        }

        /** 问题清单的可读形态，直接进错误响应（结构化形态见 {@link #problems()}）。 */
        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }
    }

    /** 编译所有显式入口；初始化可选且业务内唯一。 */
    public static Compilation compile(BusinessDefinition definition) {
        List<TriggerEntry> entries = new ArrayList<>();
        List<ConfigProblem> problems = new ArrayList<>();
        Set<String> externalNames = new LinkedHashSet<>();
        Set<String> deviceSlots = new LinkedHashSet<>();
        Set<String> knownUis = new LinkedHashSet<>(definition.uiOwners().keySet());
        String initializationFlowKey = null;

        List<Flow> flows = definition.flows();
        for (int index = 0; index < flows.size(); index++) {
            Flow flow = flows.get(index);
            String location = "flows[" + index + "]";
            FlowEntry entry = flow.entry();

            if (entry == null) {
                problems.add(ConfigProblem.error("trigger_missing", location + ".entry",
                        "显式触发器", "未配置", "请选择初始化、设备交互或外部调用触发器"));
                continue;
            }
            if (entry.isInitialization()) {
                if (initializationFlowKey != null) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.INITIALIZATION_DUPLICATED, location + ".entry",
                            "业务内最多一个初始化触发器", flow.key(), "移除重复的初始化触发器"));
                } else initializationFlowKey = flow.key();
                entries.add(TriggerEntry.fromEntry(flow.key(), entry));
                continue;
            }

            TriggerEntry compiled = TriggerEntry.fromEntry(flow.key(), entry);
            if (compiled.isExternal()) {
                if (entry.name() == null || entry.name().isBlank()) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_NAME_MISSING, location + ".entry.name",
                            "对外方法名", "空",
                            "外部触发器必须给出对外方法名——它是路由键的一半，没有它无法定位这个环节"));
                } else if (!externalNames.add(entry.name().trim())) {
                    problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_NAME_DUPLICATED,
                            location + ".entry.name",
                            "业务内唯一的对外方法名", entry.name().trim() + "（已经用过了）",
                            "改掉其中一个环节的对外方法名——同名无法判断该进哪个环节"));
                }
                // 外部触发器没有界面，也不随界面下发
                entries.add(compiled);
                continue;
            }

            if (entry.ui() == null || entry.ui().isBlank()) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_UI_MISSING, location + ".entry.ui",
                        "一个已声明的界面 key", "空",
                        "设备触发器必须说明挂在哪个界面里——规则不能单独激活，必须随一次视图下发"));
            } else if (!knownUis.contains(entry.ui().trim())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_UI_UNKNOWN, location + ".entry.ui",
                        "一个已声明的界面 key（可选：" + knownUis + "）", entry.ui().trim(),
                        "改成已声明的界面 key，或先在 uis[] 里建这个界面"));
            }
            if (entry.interaction() == null || entry.interaction().isBlank()) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_INTERACTION_MISSING,
                        location + ".entry.interaction",
                        "一个交互点（如 button.pwr.short_press）", "空",
                        "设备触发器必须说明是哪个交互点"));
            } else if (!deviceSlots.add(com.zwbd.agentnexus.sdui.orchestration.model.MenuInteraction.isMenu(entry.interaction())
                    ? entry.ui() + "#" + entry.interaction() : entry.interaction().trim())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.TRIGGER_INTERACTION_DUPLICATED,
                        location + ".entry.interaction",
                        "业务内唯一的触发", entry.interaction() + "（已经用过了）",
                        "换一个触发，或把两段逻辑合进同一个环节——业务内一个触发只对应一个环节"));
            }
            entries.add(compiled);
        }

        return new Compilation(new TriggerCatalog(definition.id(), entries, initializationFlowKey), problems);
    }

    public String businessId() {
        return businessId;
    }

    /** 真实触发器（设备 / 外部）。显式初始化入口不在其中。 */
    public List<TriggerEntry> entries() {
        return entries;
    }

    /**
     * 用**已冻结**的条目重建目录。
     *
     * <p>与 {@link #compile(BusinessDefinition)} 的区别是它不做校验：冻结副本来自一次已经通过校验的编译，
     * 再校验一遍只会产生第二种说法，而"冻结的东西就是事实"正是 D3 要的。重建时若发现条目形状不合法，
     * 会直接抛 {@link IllegalArgumentException}——那是**数据损坏**，不是用户配置错误。</p>
     */
    public static TriggerCatalog ofFrozen(String businessId, List<TriggerEntry> entries, String initializationFlowKey) {
        return new TriggerCatalog(businessId, entries == null ? List.of() : entries,
                initializationFlowKey == null || initializationFlowKey.isBlank() ? null : initializationFlowKey.trim());
    }

    /** 初始化触发环节 key；没有则 {@code null}。 */
    public String initializationFlowKey() {
        return initializationFlowKey;
    }

    /** 从冻结目录查找显式初始化入口。 */
    public Optional<TriggerEntry> initialization() {
        return initializationFlowKey == null ? Optional.empty() : entries.stream().filter(TriggerEntry::isInitialization).findFirst();
    }

    /** 按对外方法名找。 */
    public Optional<TriggerEntry> external(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        String normalized = name.trim();
        return entries.stream()
                .filter(TriggerEntry::isExternal)
                .filter(entry -> normalized.equals(entry.name()))
                .findFirst();
    }

    /** 按界面 + 交互点找。 */
    public Optional<TriggerEntry> device(String ui, String interaction) {
        if (ui == null || interaction == null) {
            return Optional.empty();
        }
        return entries.stream()
                .filter(TriggerEntry::isDevice)
                .filter(entry -> ui.trim().equals(entry.ui()) && interaction.trim().equals(entry.interaction()))
                .findFirst();
    }

    /**
     * 按运行记录里的"触发来源"反查。
     *
     * <p>设备触发器与外部触发器的来源取值**可能撞车**（一个界面上的交互点叫 {@code say}，
     * 同时也有个外部方法叫 {@code say}）。因此这个方法只作为**日志与观测**的辅助，
     * 不参与路由——路由走 {@link #external(String)} 或 {@link #device(String, String)}，
     * 那两条路径的入参形态不同，不会混。</p>
     */
    public Optional<TriggerEntry> bySource(String source) {
        if (source == null || source.isBlank()) {
            return Optional.empty();
        }
        if (TriggerEntry.SOURCE_INITIALIZATION.equals(source)) {
            return initialization();
        }
        String normalized = source.trim();
        return entries.stream().filter(entry -> normalized.equals(entry.source())).findFirst();
    }

    /** 设备触发器按界面分组 —— M5 按界面产出规则组（scene）时用。 */
    public Map<String, List<TriggerEntry>> deviceByUi() {
        Map<String, List<TriggerEntry>> grouped = new LinkedHashMap<>();
        for (TriggerEntry entry : entries) {
            if (entry.isDevice()) {
                grouped.computeIfAbsent(entry.ui(), key -> new ArrayList<>()).add(entry);
            }
        }
        return grouped;
    }

    /** 外部触发器：方法名 → 环节 key。 */
    public Map<String, String> externalRoutes() {
        Map<String, String> routes = new LinkedHashMap<>();
        for (TriggerEntry entry : entries) {
            if (entry.isExternal()) {
                routes.put(entry.name(), entry.flowKey());
            }
        }
        return routes;
    }

    /** 是否含有外部触发器 —— 决定部署时要不要签发对外凭据。 */
    public boolean hasExternal() {
        return entries.stream().anyMatch(entry -> entry.kind() == TriggerKind.EXTERNAL);
    }
}
