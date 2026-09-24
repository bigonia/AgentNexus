package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.util.Optional;

/**
 * 动作的**值契约**来源：某个动作的某个入参期望什么值、某个产出槽产出什么值。
 *
 * <h2>为什么要抽成端口，而不是让校验器自己认动作名</h2>
 * <p>完整的动作契约目录（含 {@code role} / {@code in} / {@code out} / {@code timeout_ms} / {@code errors} /
 * {@code idempotent}）归 M7「能力与契约」：它的三个来源是终端 Schema 投影、平台自带登记、外部服务注册。
 * M4 只依赖 M1，拿不到那份目录。若 M4 在校验器里写死一张动作表，M7 落地时必须把它删掉重写——
 * 而校验逻辑本身并不该因为"契约从哪来"变化。</p>
 *
 * <p>因此这里只声明**提问方式**；当前实现是 {@link PlatformActionContracts}（平台自带动作的登记表），
 * M7 补齐后换实现或用组合，校验器一行不改。</p>
 *
 * <h2>为什么"查不到"必须是 {@code Optional.empty()} 而不是兜底成 TEXT</h2>
 * <p>契约未声明与契约不匹配是两件事。多数终端动作目前**没有参数级契约**（终端 Schema 只声明动作名清单，
 * 见 {@code TerminalSchemaProjection}），此时校验必须**保持沉默**——把未知当成 TEXT 会把
 * "还不知道"变成"你写错了"，一次性报出满屏假错误。</p>
 */
public interface ActionContractSource {

    /**
     * 某个动作的某个入参期望的值种类。
     *
     * @return 未声明该契约时为空
     */
    Optional<ValueType> parameter(String action, String parameter);

    /**
     * 某个动作的某个产出槽产出的值种类。
     *
     * @return 未声明该契约时为空——此时"这个值是什么类型"不可知，涉及它的类型校验一律跳过
     */
    Optional<ValueType> output(String action, String slot);
}
