package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 菜单类模板的**原生按键** —— 被终端自己拿去导航菜单、因此不能再被平台绑定规则的按键。
 *
 * <h2>这条判据来自终端，不是平台发明的</h2>
 * <p>终端的联调脚本逐字仿真了这个行为（{@code lcd085_platform_simulator.py} 第 219～225 行）：
 * 当 {@code display.section.set} 的 {@code type} 是 {@code menu_section} 而它带的 {@code scene_id}
 * 对应的规则组里绑了 {@code button.plus.short_press} 或 {@code button.pwr.short_press}，
 * 终端**拒绝整次视图下发**并回 {@code ui_rule_conflict}。
 * 与之配套的开发服务器场景 {@code scenario_menu_conflict} 就是这条路径的回归用例。</p>
 *
 * <h2>为什么必须在平台侧预检</h2>
 * <p>{@code ui_rule_conflict} 与 {@code invalid_config} 一样是**没有字段细节的单一错误码**：
 * 它只说"冲突了"，不说"哪个环节的哪个按键"。整份配置下发失败时，平台侧若无这一条预检，
 * 用户唯一能看到的线索就是"部署失败"（§6.14 校验归属）。</p>
 *
 * <h2>按键名单的来源</h2>
 * <p>优先读**设备自己声明的** {@code surface.ui.menuNativeInput}（终端 UI Schema 的
 * {@code menu_native_input}）。只有拿不到设备能力时（配置期还没有真机，§7）才退回
 * {@link #CONTRACT_KEYS}——它是终端接入指南 §5.2 与联调脚本里那一份，属于终端约定，
 * 不是平台假设。</p>
 *
 * <p>「哪个模板是菜单」这一层配对在当前 Schema 里**没有**表达（{@code menu_native_input} 是一张平表，
 * 不带模板名），所以模板名只能按 {@link #MENU_TEMPLATE} 认。终端若将来把配对写进 Schema，
 * 这里应改为从声明中读取，而不是再维护一份名单。</p>
 */
public final class MenuNativeInputs {

    /** 终端里带原生菜单的模板名。 */
    public static final String MENU_TEMPLATE = "menu_section";

    /** 终端约定 §5.2：被菜单拿走的两个按键。 */
    public static final Set<String> CONTRACT_KEYS =
            Collections.unmodifiableSet(new LinkedHashSet<>(java.util.List.of(
                    "button.plus.short_press",
                    "button.pwr.short_press")));

    private MenuNativeInputs() {
    }

    public static boolean isMenuTemplate(String template) {
        return template != null && MENU_TEMPLATE.equals(template.trim());
    }

    /**
     * 取这份 UI 能力声明里的原生按键。
     *
     * @param ui 设备声明的 UI 能力；为 {@code null} 或没有声明 {@code menu_native_input} 时退回终端约定
     */
    public static Set<String> keysOf(DeviceCapabilities.Ui ui) {
        if (ui == null || ui.menuNativeInput() == null || ui.menuNativeInput().isEmpty()) {
            return CONTRACT_KEYS;
        }
        return Collections.unmodifiableSet(new LinkedHashSet<>(ui.menuNativeInput().keySet()));
    }
}
