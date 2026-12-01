package com.zwbd.agentnexus.sdui.v2.business;

import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;

import java.util.Arrays;

/**
 * Trigger 来源。
 *
 * <p>01_INTERACTION_MODEL.md §3 首期只支持两类：</p>
 *
 * <pre>
 * button.*              物理按钮，由输入模块产生
 * platform.trigger.*    云端 Trigger，由平台携带不透明 token 请求触发
 * </pre>
 *
 * <p><b>前缀常量一律不带尾点</b>：分隔规则只写在 {@link #infer(String)} 与
 * {@link #tokenOf(String)} 里。曾经 PHYSICAL 的前缀写成 {@code "button."}，而 {@code infer}
 * 又追加一个点拼成 {@code "button.."}，结果是<b>所有物理按键都推断不出来源</b>、整条绑定被拒绝
 * ——"平台部署成功但设备毫无反应"的一类成因正是这种前缀与分隔符的双重声明。前缀取值统一放在
 * {@link V2Names}，供投影侧共用同一份事实。</p>
 */
public enum TriggerSource {

    /** 物理输入。终端本地识别，不携带 token。 */
    PHYSICAL(V2Names.TRIGGER_SOURCE_PHYSICAL, V2Names.TRIGGER_PHYSICAL_PREFIX),
    MENU("menu", "menu.select"),

    /** 云端 Trigger。必须携带平台生成的不透明 token。 */
    PLATFORM(V2Names.TRIGGER_SOURCE_PLATFORM, V2Names.TRIGGER_PLATFORM_PREFIX);

    private final String wire;
    private final String idPrefix;

    TriggerSource(String wire, String idPrefix) {
        this.wire = wire;
        this.idPrefix = idPrefix;
    }

    public String wire() {
        return wire;
    }

    public String idPrefix() {
        return idPrefix;
    }

    /** 从绑定表声明的字符串解析；无法识别时返回 null，由校验器报错。 */
    public static TriggerSource fromWire(String value) {
        if (value == null) {
            return null;
        }
        return Arrays.stream(values())
                .filter(source -> source.wire.equalsIgnoreCase(value.trim()))
                .findFirst()
                .orElse(null);
    }

    /**
     * 按 wire trigger 名推断来源。
     *
     * <p>按前缀 + 分隔符匹配，而不是裸 {@code startsWith}：否则 {@code platform.triggerx} 会被
     * 误判成云端触发（终端接入指南 §5.1 的云端形态是 {@code platform.trigger.<token>}）。</p>
     */
    public static TriggerSource infer(String trigger) {
        if (trigger == null) {
            return null;
        }
        String value = trigger.trim();
        return Arrays.stream(values())
                .filter(source -> value.equals(source.idPrefix) || value.startsWith(source.idPrefix + "."))
                .findFirst()
                .orElse(null);
    }

    /**
     * 从 wire trigger 名中取出云端触发 token。
     *
     * <p>只对 {@link #PLATFORM} 有意义：终端把 token 编码在名字里（{@code platform.trigger.<token>}），
     * 没有独立字段。非云端形态返回 {@code null}。</p>
     */
    public static String tokenOf(String trigger) {
        if (infer(trigger) != PLATFORM) {
            return null;
        }
        String value = trigger.trim();
        String prefix = PLATFORM.idPrefix + ".";
        if (!value.startsWith(prefix)) {
            return null;
        }
        String token = value.substring(prefix.length());
        return token.isBlank() ? null : token;
    }
}
