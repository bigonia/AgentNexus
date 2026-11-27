package com.zwbd.agentnexus.sdui.orchestration.edit;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.ConfigProblem;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.validate.BusinessConfigChecker;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 编辑器服务（M10）：给前端编辑器与（将来的）Agent 提供**结构化编辑面**。
 *
 * <h2>为什么不是"整份 JSON 覆盖"</h2>
 * <p>{@code DebugController} 里已经有一个 {@code PUT} 整份覆盖保存，但它只暴露存储层语义。
 * 编辑器的真实操作是**细粒度的**——加一个环节、删一个步骤、插一步转换、把一个界面挪到初始位。
 * 整份覆盖要求前端自己维护 JSON 并算好所有下标，出错即静默破坏配置；结构化操作把下标、重复 key、
 * 位置这些容易错的东西收进平台侧，前端只传"对哪个环节、加什么"。</p>
 *
 * <h2>每次操作都"保存 + 校验"</h2>
 * <p>编辑器的节奏是"改一下就看见校验结果"。因此本类每个操作都：改定义 → {@link BusinessDefinitionStore#save}
 * 落库（产生新版本）→ {@link BusinessConfigChecker#check} 校验 → 把新定义 + 版本 + 校验结果一起返回。
 * 保存不生效、部署才生效（D3）——这里落的每一版都是"编辑中的草稿"，部署冻结时再取。</p>
 *
 * <h2>校验结果为什么跟着编辑走</h2>
 * <p>M10 的验收标准是"校验错误可被结构化修正"：编辑器点一条校验错误能跳到对应位置，
 * 类型不符能一键插转换。把校验结果塞进每个编辑响应，前端就不需要"保存完再单独调校验"——
 * 一步操作同时拿到"改成了什么样"与"这样改对不对"。</p>
 */
@Service
public class BusinessEditorService {

    private final BusinessDefinitionStore store;
    private final BusinessConfigChecker checker;
    private final BusinessEditorPayloadParser payloadParser;

    public BusinessEditorService(BusinessDefinitionStore store, BusinessConfigChecker checker,
                                 BusinessEditorPayloadParser payloadParser) {
        this.store = store;
        this.checker = checker;
        this.payloadParser = payloadParser;
    }

    /**
     * 一次编辑操作的结果：落库后的新定义、版本、校验结论。
     *
     * @param definition 落库后的新定义（编解码往返后的形态）
     * @param version    这次保存产生的版本号
     * @param validation 校验结论（{@code null} 表示操作被拒绝、未落库）
     * @param error      操作被拒绝的原因（重复 key、找不到环节这类）；成功时为 {@code null}
     */
    public record EditResult(BusinessDefinition definition, int version,
                             BusinessConfigChecker.Result validation, String error) {

        public boolean ok() {
            return error == null;
        }

        public BusinessEditorResponse projection() {
            if (!ok()) {
                return new BusinessEditorResponse.Rejected(error);
            }
            return new BusinessEditorResponse.Saved(definition.id(), version,
                    validation == null ? null : validation.projection());
        }
    }

    /** 读取当前定义；不存在时返回 {@code null}。 */
    public BusinessDefinition current(String businessId) {
        return store.find(businessId).map(BusinessDefinitionStore.Stored::definition).orElse(null);
    }

    // ── 环节 ────────────────────────────────────────────────────────────────

    /** 新增环节；允许保存未配置入口的草稿，校验时提示补全显式触发器。 */
    public EditResult addFlow(String businessId, Flow flow) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        if (current.flow(flow.key()).isPresent()) {
            return rejected("环节 key 已存在: " + flow.key());
        }
        List<Flow> flows = new ArrayList<>(current.flows());
        flows.add(flow);
        return saveAndCheck(current.withFlows(flows));
    }

    /** Decodes and applies a flow payload at the orchestration boundary. */
    public EditResult addFlowPayload(String businessId, Map<String, Object> payload) {
        return addFlow(businessId, payloadParser.flow(payload));
    }

    /** 删除一个环节。 */
    public EditResult removeFlow(String businessId, String flowKey) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        List<Flow> flows = current.flows().stream()
                .filter(flow -> !flow.key().equals(flowKey))
                .toList();
        if (flows.size() == current.flows().size()) {
            return rejected("环节不存在: " + flowKey);
        }
        return saveAndCheck(current.withFlows(flows));
    }

    // ── 步骤 ────────────────────────────────────────────────────────────────

    /**
     * 在环节的某一步之后插入一步（{@code atIndex} 省略或超出时追加到末尾）。
     *
     * <p>步骤的 {@link FlowStep#ACTION_PLATFORM_CALLBACK}（{@code platform.callback}）是平台隐含的续接标记，
     * 用户不可编辑——由编译期自动插入，因此这里**不允许显式添加**它。</p>
     */
    public EditResult addStep(String businessId, String flowKey, FlowStep step, Integer atIndex) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        if (step.isCallback()) {
            return rejected("platform.callback 是平台隐含的续接标记，用户不可编辑");
        }
        Flow target = current.flow(flowKey).orElse(null);
        if (target == null) {
            return rejected("环节不存在: " + flowKey);
        }
        List<FlowStep> steps = new ArrayList<>(target.steps());
        int insertAt = atIndex == null || atIndex < 0 || atIndex > steps.size()
                ? steps.size() : atIndex;
        steps.add(insertAt, step);

        List<Flow> flows = new ArrayList<>(current.flows());
        int flowIndex = indexOfFlow(flows, flowKey);
        flows.set(flowIndex, Flow.of(target.key(), target.entry(), steps));
        return saveAndCheck(current.withFlows(flows));
    }

    /** Decodes and applies a step payload at the orchestration boundary. */
    public EditResult addStepPayload(String businessId, String flowKey,
                                     Map<String, Object> payload, Integer atIndex) {
        return addStep(businessId, flowKey, payloadParser.step(payload), atIndex);
    }

    /** 删除环节里的一步。 */
    public EditResult removeStep(String businessId, String flowKey, int stepIndex) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        Flow target = current.flow(flowKey).orElse(null);
        if (target == null) {
            return rejected("环节不存在: " + flowKey);
        }
        if (stepIndex < 0 || stepIndex >= target.steps().size()) {
            return rejected("步骤下标越界: " + stepIndex);
        }
        List<FlowStep> steps = new ArrayList<>(target.steps());
        steps.remove(stepIndex);

        List<Flow> flows = new ArrayList<>(current.flows());
        int flowIndex = indexOfFlow(flows, flowKey);
        flows.set(flowIndex, Flow.of(target.key(), target.entry(), steps));
        return saveAndCheck(current.withFlows(flows));
    }

    /**
     * 一键插入并接线转换步骤（R13）：将指定错配引用送入转换器，再把产物接回目标入参。
     *
     * <p>调用方给出错配的来源引用及目标参数/绑定；平台自动生成临时产物名并改写消费者，
     * 因而一次编辑即可形成完整的数据通路。</p>
     *
     * <p>转换动作只认两个（{@link ValueType#convertible}）：{@code ai.stt}（audio → text）与
     * {@code ai.tts}（text → audio）。其它一律拒绝——R13 明确"只有 text ↔ audio 允许插入转换"。</p>
     */
    public EditResult insertConverter(String businessId, String flowKey, int beforeStepIndex,
                                      String converter, String sourceReference,
                                      String targetKind, String targetName) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        Flow target = current.flow(flowKey).orElse(null);
        if (target == null) {
            return rejected("环节不存在: " + flowKey);
        }
        if (beforeStepIndex < 0 || beforeStepIndex >= target.steps().size()) {
            return rejected("步骤下标越界: " + beforeStepIndex);
        }
        String action = converter == null ? null : converter.trim();
        if (!PlatformActionContracts.AI_STT.equals(action) && !PlatformActionContracts.AI_TTS.equals(action)) {
            return rejected("只支持插入 ai.stt / ai.tts 转换（R13），收到: "
                    + converter);
        }
        ValueReference source = ValueReference.parse(sourceReference);
        if (source == null) {
            return rejected("sourceReference 必须是 @引用");
        }
        targetKind = targetKind == null ? "" : targetKind.trim();
        targetName = targetName == null ? "" : targetName.trim();
        if (targetName.isBlank() || (!"with".equals(targetKind) && !"bind".equals(targetKind))) {
            return rejected("targetKind 必须是 with 或 bind，且 targetName 不能为空");
        }
        List<FlowStep> steps = new ArrayList<>(target.steps());
        FlowStep consumer = steps.get(beforeStepIndex);
        ValueReference mismatched;
        if ("with".equals(targetKind)) {
            ValueArgument old = consumer.with().get(targetName);
            mismatched = old == null ? null : old.reference();
        } else {
            ValueArgument old = consumer.bind().get(targetName);
            mismatched = old == null ? null : old.reference();
        }
        if (mismatched == null || !mismatched.equals(source)) {
            return rejected("指定的目标字段未引用 sourceReference: " + targetKind + "." + targetName);
        }
        // 动作契约槽名必须与运行时 executor 一致，否则产物不会进入调用作用域。
        String inputSlot = PlatformActionContracts.AI_STT.equals(action) ? "audio" : "text";
        String outputSlot = PlatformActionContracts.AI_STT.equals(action) ? "text" : "audio";
        String outputName = uniqueName(target, flowKey + "." + beforeStepIndex + ".converted");
        FlowStep converterStep = new FlowStep(null, action,
                Map.of(inputSlot, ValueArgument.Reference.of(source)),
                Map.of(outputSlot, ValueReference.of(outputName)), null, Map.of());
        ValueReference converted = ValueReference.of(outputName);
        if ("with".equals(targetKind)) {
            Map<String, ValueArgument> with = new java.util.LinkedHashMap<>(consumer.with());
            with.put(targetName, ValueArgument.Reference.of(converted));
            steps.set(beforeStepIndex, consumer.withParameters(with));
        } else {
            Map<String, ValueArgument> bind = new java.util.LinkedHashMap<>(consumer.bind());
            bind.put(targetName, ValueArgument.Reference.of(converted));
            steps.set(beforeStepIndex, consumer.withUi(consumer.ui(), bind));
        }
        steps.add(beforeStepIndex, converterStep);

        List<Flow> flows = new ArrayList<>(current.flows());
        int flowIndex = indexOfFlow(flows, flowKey);
        flows.set(flowIndex, Flow.of(target.key(), target.entry(), steps));
        return saveAndCheck(current.withFlows(flows));
    }

    // ── 界面资源 ────────────────────────────────────────────────────────────

    /** 新增一个界面资源。 */
    public EditResult addUi(String businessId, UiResource ui) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        if (current.ui(ui.key()).isPresent()) {
            return rejected("界面 key 已存在: " + ui.key());
        }
        List<UiResource> uis = new ArrayList<>(current.uis());
        uis.add(ui);
        return saveAndCheck(current.withUis(uis));
    }

    /** Decodes and applies a UI resource payload at the orchestration boundary. */
    public EditResult addUiPayload(String businessId, Map<String, Object> payload) {
        return addUi(businessId, payloadParser.ui(payload));
    }

    /** 删除一个界面资源。被环节引用的界面不应删除——那会让引用悬空（由校验报出）。 */
    public EditResult removeUi(String businessId, String uiKey) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        List<UiResource> uis = current.uis().stream()
                .filter(ui -> !ui.key().equals(uiKey))
                .toList();
        if (uis.size() == current.uis().size()) {
            return rejected("界面不存在: " + uiKey);
        }
        return saveAndCheck(current.withUis(uis));
    }

    // ── 镜像 ────────────────────────────────────────────────────────────────

    /**
     * 启用镜像：保留作者配置，部署时为对端实例化同一套本机行为。
     *
     * <p>不修改原草稿的步骤目标与界面归属；单设备形态下镜像自动失效，
     * 因此返回错误而不是产出无效镜像。</p>
     */
    public EditResult generateMirror(String businessId) {
        BusinessDefinition current = current(businessId);
        if (current == null) {
            return rejected("业务定义不存在: " + businessId);
        }
        if (current.devices().isSingleDevice()) {
            return rejected("单设备形态下镜像自动失效（R23），没有可互换的对象");
        }
        return saveAndCheck(current.withMirror(true));
    }


    // ── 内部 ────────────────────────────────────────────────────────────────

    private EditResult saveAndCheck(BusinessDefinition definition) {
        int expectedRevision = store.find(definition.id()).map(BusinessDefinitionStore.Stored::revision).orElse(0);
        BusinessDefinitionStore.Stored stored = store.save(definition, "editor", expectedRevision);
        BusinessConfigChecker.Result validation = checker.check(stored.definition());
        return new EditResult(stored.definition(), stored.revision(), validation, null);
    }

    private static EditResult rejected(String message) {
        return new EditResult(null, 0, null, message);
    }

    private static int indexOfFlow(List<Flow> flows, String flowKey) {
        for (int i = 0; i < flows.size(); i++) {
            if (flows.get(i).key().equals(flowKey)) {
                return i;
            }
        }
        return -1;
    }

    private static String uniqueName(Flow flow, String base) {
        String candidate = base;
        int suffix = 1;
        while (flow.producedReferences().containsKey(candidate)) {
            candidate = base + "." + (suffix++);
        }
        return candidate;
    }

}
