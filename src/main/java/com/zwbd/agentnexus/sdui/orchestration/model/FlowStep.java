package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一个步骤：**动作 + 参数 +（可选）产出**；落在设备上的步骤再带一个目标。
 *
 * <p>"由谁执行"是**动作自带的**，不是配置项（业务模型 §5.2）：因此平台步骤（转写、语音合成这类）
 * **不选目标**，只有落在设备上的步骤才带 {@code target}。{@link #target()} 为 {@code null}
 * 就等于"平台自己做"。</p>
 *
 * @param target   目标槽位；{@code null} = 平台自己执行（如 {@code ai.stt}）
 * @param action   动作名（终端 Schema 的动作名，或平台内置动作名）
 * @param with     入参：参数名 → 实参（字面量或引用）
 * @param produces 产出：**动作声明的输出槽名 → 本次产出注册的引用名**。
 *                 字段名叫 {@code produces} 而不是 {@code out}，就是为了避免读成"命令有了返回值"——
 *                 录音结束这类动作终端侧只做 {@code stop}，上传 / 合并 / 资源化藏在平台里，
 *                 配置只写"这次调用产出了什么"（业务模型 §5.4）
 * @param ui       仅 {@link #ACTION_UI_SHOW}：要显示哪个界面资源
 * @param bind     仅 {@link #ACTION_UI_SHOW}：界面字段名 → 引用（值在这里绑定，不在界面里写死）
 */
public record FlowStep(DeviceRole target,
                       String action,
                       Map<String, ValueArgument> with,
                       Map<String, ValueReference> produces,
                       String ui,
                       Map<String, ValueReference> bind) {

    /** 平台隐含的续接标记：{@code { "action": "platform.callback" }}。用户只读，不可编辑。 */
    public static final String ACTION_PLATFORM_CALLBACK = "platform.callback";

    /**
     * 显示界面是**普通步骤**：{@code { "target": "...", "action": "ui.show", "ui": "...", "bind": {...} }}。
     *
     * <p>旧草案里的 {@code present} 独立字段由此移除（业务模型 §3.2）——界面只是"要显示的界面资源"，
     * 值在这一步绑定。</p>
     */
    public static final String ACTION_UI_SHOW = "ui.show";

    public FlowStep {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("步骤动作名不能为空");
        }
        action = action.trim();
        with = with == null ? Map.of() : ModelCollections.immutable(with);
        produces = produces == null ? Map.of() : ModelCollections.immutable(produces);
        bind = bind == null ? Map.of() : ModelCollections.immutable(bind);
    }

    /** 落在设备上的步骤：带目标。 */
    public static FlowStep deviceStep(DeviceRole target, String action) {
        return new FlowStep(target, action, Map.of(), Map.of(), null, Map.of());
    }

    /** 平台自己执行的步骤：不选目标。 */
    public static FlowStep platformStep(String action) {
        return new FlowStep(null, action, Map.of(), Map.of(), null, Map.of());
    }

    /** 平台隐含的续接步骤。 */
    public static FlowStep callback() {
        return platformStep(ACTION_PLATFORM_CALLBACK);
    }

    /** 是否落在设备上执行（带目标）。 */
    public boolean isDeviceStep() {
        return target != null;
    }

    /** 是否由平台自己执行（不选目标）。 */
    public boolean isPlatformStep() {
        return target == null;
    }

    /** 是否是平台隐含的续接标记。 */
    public boolean isCallback() {
        return ACTION_PLATFORM_CALLBACK.equals(action);
    }

    /** 是否是显示界面的步骤。 */
    public boolean isUiShow() {
        return ACTION_UI_SHOW.equals(action);
    }

    public FlowStep withTarget(DeviceRole newTarget) {
        return new FlowStep(newTarget, action, ModelCollections.mutable(with),
                ModelCollections.mutable(produces), ui, ModelCollections.mutable(bind));
    }

    public FlowStep withAction(String newAction) {
        return new FlowStep(target, newAction, ModelCollections.mutable(with),
                ModelCollections.mutable(produces), ui, ModelCollections.mutable(bind));
    }

    public FlowStep withUi(String newUi, Map<String, ValueReference> newBind) {
        return new FlowStep(target, action, ModelCollections.mutable(with),
                ModelCollections.mutable(produces), newUi,
                newBind == null ? Map.of() : ModelCollections.mutable(newBind));
    }

    public FlowStep withParameters(Map<String, ValueArgument> newWith) {
        return new FlowStep(target, action, newWith == null ? Map.of() : ModelCollections.mutable(newWith),
                ModelCollections.mutable(produces), ui, ModelCollections.mutable(bind));
    }

    public FlowStep withProduces(Map<String, ValueReference> newProduces) {
        return new FlowStep(target, action, ModelCollections.mutable(with),
                newProduces == null ? Map.of() : ModelCollections.mutable(newProduces), ui,
                ModelCollections.mutable(bind));
    }
}
