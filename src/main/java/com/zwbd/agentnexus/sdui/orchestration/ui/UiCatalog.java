package com.zwbd.agentnexus.sdui.orchestration.ui;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.section.SectionTypeCatalog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 一份业务定义编译出来的**界面资源目录** —— {@code uis[]} 的一份可引用视图。
 *
 * <h2>界面是"资源"，所以它必须只有一个副本</h2>
 * <p>同一个界面会被多处引用（多个按键都切到它、本机与对端都显示它）。若链路里内联一份界面内容，
 * 这个界面就会被复制成多份，改一处不生效（业务模型 §4）。因此配置里只放 {@code key}，
 * 内容只在这里有一份；{@link UiEntry#referencedBy()} 把"被谁引用"算出来，
 * 是为了让"改一处即生效"这件事**可被外部看见**——它本来是个不可观测的性质。</p>
 *
 * <h2>"初始界面"不是一个字段</h2>
 * <p>**第一个配置的界面就是初始界面**（业务模型 §4），顺序由 {@code uis[]} 的次序表达。
 * 加一个 {@code initial: true} 字段会造出第二份真值：用户拖一下顺序，两处就不一致了。</p>
 *
 * <h2>本类只查两件事</h2>
 * <p>界面 key 重复、模板名不在 {@link SectionTypeCatalog} 里。引用能否解析（某个 {@code ui.show}
 * 指向不存在的界面）归 {@link ScreenPlan}——它是唯一会走 {@code ui.show} 步骤的地方；
 * 与其让两个类各走一遍引用，不如让走的那一处报出来，M4 只负责把问题汇成机器可读形状。</p>
 */
public final class UiCatalog {

    private final String businessId;
    private final List<UiEntry> entries;

    private UiCatalog(String businessId, List<UiEntry> entries) {
        this.businessId = businessId;
        this.entries = List.copyOf(entries);
    }

    /**
     * 一条界面资源。
     *
     * @param initial      是否是初始界面（= 配置里的第一个）。**由顺序推出，不是配置字段**
     * @param referencedBy 引用了这个界面的环节 key，按出现顺序去重
     */
    public record UiEntry(String key,
                          DeviceRole owner,
                          String template,
                          Map<String, Object> fields,
                          boolean initial,
                          List<String> referencedBy) {
    }

    public record Compilation(UiCatalog catalog, List<ConfigProblem> problems) {

        /** **只有 ERROR 才阻止部署**：孤儿界面是提醒，不是"不能用"。 */
        public boolean ok() {
            return problems.stream().noneMatch(ConfigProblem::isError);
        }

        /** 可读投影；结构化形态见 {@link #problems()}（共享的 {@link ConfigProblem}）。 */
        public List<String> messages() {
            return problems.stream().map(ConfigProblem::toString).toList();
        }
    }

    /**
     * 编译界面资源目录。
     *
     * @param sectionTypes 平台的 Section 类型目录（界面模板的**唯一**白名单来源）。
     *                     传 {@code null} 表示不校验模板存在性——只有"平台还没装载类型目录"这种
     *                     异常场景会出现，此时宁可少报一类问题，也不要凭空通过或凭空拒绝。
     */
    public static Compilation compile(BusinessDefinition definition, SectionTypeCatalog sectionTypes) {
        List<ConfigProblem> problems = new ArrayList<>();
        Map<String, List<String>> referencedBy = references(definition);
        Set<String> keys = new LinkedHashSet<>();
        List<UiEntry> entries = new ArrayList<>();

        List<UiResource> uis = definition.uis();
        for (int index = 0; index < uis.size(); index++) {
            UiResource resource = uis.get(index);
            String location = "uis[" + index + "]";
            if (!keys.add(resource.key())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_KEY_DUPLICATED, location + ".key",
                        "业务内唯一的界面 key", resource.key() + "（已经用过了）",
                        "改掉其中一个界面的 key——key 是引用名，重复会让'改一处即生效'变成只改了其中一份"));
            }
            if (resource.template() == null || resource.template().isBlank()) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_TEMPLATE_MISSING, location + ".template",
                        "一个模板名", "空",
                        "界面必须指定模板——模板决定字段与容量，不能省略"));
            } else if (sectionTypes != null && !sectionTypes.isValidType(resource.template().trim())) {
                problems.add(ConfigProblem.error(ConfigProblem.Codes.UI_TEMPLATE_UNKNOWN, location + ".template",
                        "平台 Section 类型目录里的模板（可选：" + sectionTypes.allTypes() + "）",
                        resource.template().trim(),
                        "换一个已登记的模板"));
            }
            entries.add(new UiEntry(resource.key(), resource.owner(), resource.template(), resource.fields(),
                    index == 0,
                    List.copyOf(referencedBy.getOrDefault(resource.key(), List.of()))));
        }

        // 没有任何环节引用的界面：不是错误（用户可能刚建好还没用上），但编辑器要看得见，
        // 否则"配了个界面却哪都没用"只能靠人肉翻配置。
        for (int index = 0; index < entries.size(); index++) {
            UiEntry entry = entries.get(index);
            if (entry.referencedBy().isEmpty()) {
                problems.add(ConfigProblem.warning(ConfigProblem.Codes.UI_UNREFERENCED, "uis[" + index + "]",
                        "被至少一个环节引用", entry.key() + " 没有任何环节引用",
                        "在某个环节里显示它（ui.show），或删掉它"));
            }
        }

        return new Compilation(new UiCatalog(definition.id(), entries), problems);
    }

    /**
     * 算出"每个界面被哪些环节引用"。
     *
     * <p>两处引用都算：设备触发器挂着的界面（{@link Flow#entry()} 的 {@code ui}）与
     * {@code ui.show} 步骤里的界面。**只算环节级别的去重**——同一环节引两次只记一次，
     * 因为这里回答的是"改一处会影响哪些环节"。</p>
     */
    private static Map<String, List<String>> references(BusinessDefinition definition) {
        Map<String, List<String>> referencedBy = new LinkedHashMap<>();
        for (Flow flow : definition.flows()) {
            Set<String> keys = flow.referencedUis();
            for (String key : keys) {
                if (key == null || key.isBlank()) {
                    continue;
                }
                String normalized = key.trim();
                List<String> flows = referencedBy.computeIfAbsent(normalized, ignored -> new ArrayList<>());
                if (!flows.contains(flow.key())) {
                    flows.add(flow.key());
                }
            }
        }
        return referencedBy;
    }

    public String businessId() {
        return businessId;
    }

    public List<UiEntry> entries() {
        return entries;
    }

    /** 初始界面（配置里的第一个）；没有界面时为空。 */
    public Optional<UiEntry> initial() {
        return entries.stream().filter(UiEntry::initial).findFirst();
    }

    public Optional<UiEntry> byKey(String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        String normalized = key.trim();
        return entries.stream().filter(entry -> normalized.equals(entry.key())).findFirst();
    }

    /** 归属某个槽位的界面。单设备形态下全部界面都是本机的。 */
    public List<UiEntry> ownedBy(DeviceRole role) {
        return entries.stream().filter(entry -> entry.owner() == role).toList();
    }

    /** 被 {@code ui.show} 或设备触发器引用的界面数 —— "同一界面被多处引用只存一份"的可观测面。 */
    public long referencedCount() {
        return entries.stream().filter(entry -> !entry.referencedBy().isEmpty()).count();
    }

    /** 没有任何环节引用的界面。它们是资源抽屉里的"孤儿"，值得让编辑器看见。 */
    public List<UiEntry> orphans() {
        return entries.stream().filter(entry -> entry.referencedBy().isEmpty()).toList();
    }

    static List<FlowStep> uiShowSteps(Flow flow) {
        return flow.steps().stream().filter(FlowStep::isUiShow).toList();
    }
}
