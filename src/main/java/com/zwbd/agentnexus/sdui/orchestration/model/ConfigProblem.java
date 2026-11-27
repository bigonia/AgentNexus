package com.zwbd.agentnexus.sdui.orchestration.model;

import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 一条配置校验问题：**位置 + 期望 + 实际 + 怎么改**（M4.5）。
 *
 * <h2>为什么这个概念不归某一个目录包</h2>
 * <p>它被三方共用：触发器目录（{@code TriggerCatalog}）、界面目录（{@code UiCatalog}）、
 * 屏幕声明（{@code ScreenPlan}），以及做汇总的 {@code BusinessConfigValidator}。
 * 放进其中任何一方，另外两方就得反向依赖它，形成包环；因此它落在 {@code model}——
 * 这里是编排模型与编辑器之间的**共同词汇**，与 {@link ValueType} 的定位相同。</p>
 *
 * <h2>为什么必须是四段式，而不是一句话</h2>
 * <p>R26/M4.5 要求"AI 通过结构化错误自愈"：编辑器要能**点一条跳到对应位置**（{@code location}）、
 * 在那一格上显示"这里要音频"（{@code expected} / {@code actual}），并给出可执行的下一步
 * （{@code fix}）。合成一句话之后这三件事都只能靠解析字符串还原，而字符串是给人读的、会改。</p>
 *
 * <p>唯一的例外是 {@link #converter}：类型不符但**允许一键插入转换**时，编辑器需要知道插哪个动作
 * （{@code ai.stt} / {@code ai.tts}，R13）。把它塞进 {@code fix} 的文案里就等于把机器信息降级成人类语言。</p>
 *
 * @param severity  严重度。{@link Severity#ERROR} 阻止部署，{@link Severity#WARNING} 只提示
 * @param code      稳定的机器码，取值见 {@link Codes}。**不要用文案做判据**
 * @param location  可定位的路径，形如 {@code flows[1].steps[2].with.audio} / {@code uis[0].template}
 * @param expected  这里期望什么；未知时为 {@code null}
 * @param actual    实际是什么；未知时为 {@code null}
 * @param fix       怎么改——一句话，面向用户
 * @param converter 仅类型不符且可转换时：要插入的转换动作名（如 {@code ai.tts}），否则 {@code null}
 */
public record ConfigProblem(Severity severity,
                            String code,
                            String location,
                            String expected,
                            String actual,
                            String fix,
                            String converter) {

    /** 严重度。只有两个取值——"提示 / 警告 / 错误"三级会让"能不能部署"变成一个需要解释的问题。 */
    public enum Severity {
        ERROR,
        WARNING;

        @JsonValue
        public String wireValue() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }
    }

    public ConfigProblem {
        severity = severity == null ? Severity.ERROR : severity;
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException("校验问题必须有机器码");
        }
        if (location == null || location.isBlank()) {
            throw new IllegalArgumentException("校验问题必须有位置：" + code);
        }
        fix = fix == null ? "" : fix.trim();
    }

    public static ConfigProblem error(String code, String location, String expected, String actual, String fix) {
        return new ConfigProblem(Severity.ERROR, code, location, expected, actual, fix, null);
    }

    public static ConfigProblem error(String code, String location, String fix) {
        return error(code, location, null, null, fix);
    }

    /** 类型不符但可以一键插入转换（R13）：{@code converter} 是要插的那一步。 */
    public static ConfigProblem convertible(String code, String location, String expected, String actual,
                                            String fix, String converter) {
        return new ConfigProblem(Severity.ERROR, code, location, expected, actual, fix, converter);
    }

    public static ConfigProblem warning(String code, String location, String expected, String actual, String fix) {
        return new ConfigProblem(Severity.WARNING, code, location, expected, actual, fix, null);
    }

    public boolean isError() {
        return severity == Severity.ERROR;
    }

    /**
     * 可读单行：{@code 位置: 怎么改（期望 X，实际 Y）}。
     *
     * <p>它是结构化结果的**投影**，不是第二份真值——两处都存在于响应里只是为了让人在日志里也能看懂，
     * 判据一律读 {@link #code()} 与 {@link #location()}。</p>
     */
    @Override
    public String toString() {
        StringBuilder text = new StringBuilder(location).append(": ").append(fix);
        if (expected != null || actual != null) {
            text.append("（期望 ").append(expected).append("，实际 ").append(actual).append("）");
        }
        if (converter != null) {
            text.append("（可插入转换：").append(converter).append("）");
        }
        return text.toString();
    }

    /**
     * 机器码。**取值为稳定契约**：编辑器与验收脚本按它分支，文案可以随便改。
     *
     * <p>命名按"谁的问题"分组，前缀即归属：{@code reference_}（值引用）、{@code type_} / {@code ui_field_}（类型）、
     * {@code scene_} / {@code menu_}（额度与冲突）、{@code target_} / {@code ui_} / {@code local_}（槽位与归属）、
     * {@code trigger_}（触发器目录）、{@code flow_}（环节结构）。</p>
     */
    public static final class Codes {

        private Codes() {
        }

        // ── 值引用（M4.1）──

        /** 引用的名字在本环节内没有声明。 */
        public static final String REFERENCE_UNRESOLVED = "reference_unresolved";

        /** 引用的值产出于**后面的**步骤——"这个值在这里还用不了"（R26）。 */
        public static final String REFERENCE_BEFORE_PRODUCED = "reference_before_produced";

        /** 引用的值属于**另一个环节**。值只在本次交互内可见，不能跨环节引用（§8.4）。 */
        public static final String REFERENCE_CROSS_FLOW = "reference_cross_flow";

        /** 同一个引用名被产出了两次：后面那一次会悄悄覆盖前面那次。 */
        public static final String REFERENCE_DUPLICATED = "reference_duplicated";

        /** 产出了但没人用——资源抽屉里的孤儿，值得让编辑器看见。 */
        public static final String REFERENCE_UNUSED = "reference_unused";

        /** 触发器交给环节的值，类型名写错了（不在 <code>text/number/series/image/audio</code> 里）。 */
        public static final String REFERENCE_TYPE_UNKNOWN = "reference_type_unknown";

        /** 触发器给了环节值，但环节的步骤从来不引用它们。 */
        public static final String TRIGGER_VALUE_UNUSED = "trigger_value_unused";

        // ── 类型契约（M4.2）──

        /** 类型与期望不符。{@link ConfigProblem#converter()} 非空时表示可以一键插入转换（R13）。 */
        public static final String TYPE_MISMATCH = "type_mismatch";

        /** 绑定的界面字段在这一类模板里不存在。 */
        public static final String UI_FIELD_UNKNOWN = "ui_field_unknown";

        /** 该字段不可参数化（{@code parameterizable: false}），只能写字面值。 */
        public static final String UI_FIELD_NOT_PARAMETERIZABLE = "ui_field_not_parameterizable";

        /** 界面静态字段或合成后的字段值与模板声明不符。 */
        public static final String UI_FIELD_INVALID = "ui_field_invalid";

        /** 静态值与本步绑定合成后，模板要求的字段仍然缺失或为空。 */
        public static final String UI_FIELD_REQUIRED = "ui_field_required";

        // ── 额度与菜单冲突（M4.3）──

        /** 整机 scene 额度超了（含同机其他业务已占用的部分）。 */
        public static final String SCENE_QUOTA_EXCEEDED = "scene_quota_exceeded";

        /** 菜单模板的原生按键又被绑了一条规则——终端会以 {@code ui_rule_conflict} 拒绝整次视图下发。 */
        public static final String MENU_NATIVE_CONFLICT = "menu_native_conflict";
        public static final String MENU_BINDING_INVALID = "menu_binding_invalid";
        public static final String MENU_ACTION_MISSING = "menu_action_missing";

        // ── 槽位与归属（M4.4）──

        /** 没有声明本机槽位。 */
        public static final String LOCAL_SLOT_MISSING = "local_slot_missing";

        /** 用到了对端（步骤目标或界面归属），但没声明对端槽位。 */
        public static final String TARGET_NOT_DECLARED = "target_not_declared";

        /** 声明了对端槽位却没有任何地方用到——可以省略（§7）。 */
        public static final String TARGET_UNUSED = "target_unused";

        /** 单设备形态下 {@code mirror} 自动失效（R23）。 */
        public static final String MIRROR_INEFFECTIVE = "mirror_ineffective";

        /** 显示界面的步骤没写要显示哪个界面。 */
        public static final String UI_MISSING = "ui_missing";

        /** 步骤的目标与它要显示的界面归属不一致：界面属于另一端，却被要求在这一端显示。 */
        public static final String UI_OWNER_MISMATCH = "ui_owner_mismatch";

        // ── 编译与下沉（M5）──

        /** 动作不可下沉到终端本地响应序列（能力 Schema 未声明、或 usableIn 不含 binding）。 */
        public static final String ACTION_NOT_SINKABLE = "action_not_sinkable";
        public static final String ACTION_PARAMETER_REQUIRED = "action_parameter_required";

        // ── 触发器目录 ──

        public static final String TRIGGER_NAME_DUPLICATED = "trigger_name_duplicated";
        public static final String TRIGGER_INTERACTION_DUPLICATED = "trigger_interaction_duplicated";
        public static final String TRIGGER_UI_MISSING = "trigger_ui_missing";
        public static final String TRIGGER_UI_UNKNOWN = "trigger_ui_unknown";
        public static final String TRIGGER_INTERACTION_MISSING = "trigger_interaction_missing";
        public static final String TRIGGER_NAME_MISSING = "trigger_name_missing";
        public static final String INITIALIZATION_DUPLICATED = "initialization_duplicated";

        // ── 界面资源目录 ──

        public static final String UI_KEY_DUPLICATED = "ui_key_duplicated";
        public static final String UI_TEMPLATE_MISSING = "ui_template_missing";
        public static final String UI_TEMPLATE_UNKNOWN = "ui_template_unknown";
        /** 模板存在于平台目录，但目标设备 Schema 未声明支持。 */
        public static final String UI_TEMPLATE_UNSUPPORTED = "ui_template_unsupported";
        /** 需要下发界面资源时，目标设备没有已同步的 UI 能力 Schema。 */
        public static final String UI_CAPABILITY_UNAVAILABLE = "ui_capability_unavailable";
        public static final String UI_UNREFERENCED = "ui_unreferenced";
        public static final String UI_SHOW_UNKNOWN = "ui_show_unknown";
    }
}
