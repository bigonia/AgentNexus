package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.util.List;
import java.util.Map;

/**
 * 一个动作的<b>值契约</b>（M7.1）：它扮演什么角色、吃进什么、吐出什么、怎么失败。
 *
 * <p>它只覆盖"有输入输出的处理步骤"（业务模型 §5.1）：源（{@code source.*}）、转换器（{@code ai.*}）、
 * 执行器（{@code device.*}）。<b>不是</b> provider 能力——主视图下发（{@code display.*}）、音频下行
 * （{@code audio.*}）、续接（{@code platform.interaction.report}）是平台与终端的内建出口，本地实现，
 * 不走 provider 传输层，因此也不在这里登记。</p>
 *
 * <h2>与 {@code PlatformActionContracts} 的关系</h2>
 * <p>M4 建了 {@code ActionContractSource} 端口 + {@code PlatformActionContracts} 种子实现，只回答
 * "入参 / 产出是什么值种类"这一个问题（因为 M4 依赖 M1，拿不到完整目录）。本类是那份契约的
 * <b>完整形态</b>：补上 {@code role} / {@code version} / {@code timeoutMs} / {@code errors} /
 * {@code idempotent}，作为 M7 能力目录的统一条目。两者不冲突——本类的 {@code in}/{@code out}
 * 与 {@code PlatformActionContracts} 的入参 / 产出表同源。</p>
 *
 * <h2>为什么值种类用 {@link ValueType} 而不是 JSON 类型</h2>
 * <p>契约描述的是"这个槽吃 / 吐<b>什么值</b>"（文本、一段音频、一张图……），不是参数的 JSON 形态。
 * 终端 Schema 只声明动作名清单、不含参数约束（{@code TerminalSchemaProjection} 已写明），所以终端
 * 动作的 {@code in}/{@code out} 往往为空表——"不知道"不假装成"没有"。</p>
 *
 * @param action      动作名（终端 Schema 动作名，或平台内置动作名如 {@code ai.stt}）
 * @param role        契约角色：{@code source} / {@code converter} / {@code executor}
 * @param version     契约版本（平台侧自描述，与终端 Schema 的 {@code schemaVersion} 无关）
 * @param in          入参槽：参数名 → 值种类
 * @param out         产出槽：输出名 → 值种类
 * @param timeoutMs   单次调用超时（毫秒）；{@code null} 表示用平台默认
 * @param errors      可能抛出的错误码（机器可读，供调用层映射）
 * @param idempotent  是否幂等（重复调用不产生副作用；决定调用层是否安全重试）
 */
public record ActionContract(
        String action,
        String role,
        String version,
        Map<String, ValueType> in,
        Map<String, ValueType> out,
        Integer timeoutMs,
        List<String> errors,
        boolean idempotent
) {

    /** 契约角色常量。 */
    public static final String ROLE_SOURCE = "source";
    public static final String ROLE_CONVERTER = "converter";
    public static final String ROLE_EXECUTOR = "executor";

    public ActionContract {
        if (action == null || action.isBlank()) {
            throw new IllegalArgumentException("动作名不能为空");
        }
        action = action.trim();
        in = in == null ? Map.of() : Map.copyOf(in);
        out = out == null ? Map.of() : Map.copyOf(out);
        errors = errors == null ? List.of() : List.copyOf(errors);
    }

    /** 入参槽的期望值种类；未声明该入参时为空。 */
    public ValueType inType(String parameter) {
        return in.get(parameter);
    }

    /** 产出槽的值种类；未声明该产出时为空。 */
    public ValueType outType(String slot) {
        return out.get(slot);
    }
}
