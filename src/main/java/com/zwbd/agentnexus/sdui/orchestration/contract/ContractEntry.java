package com.zwbd.agentnexus.sdui.orchestration.contract;

/**
 * 能力目录里的一个条目：一条契约 + 它的来源。
 *
 * <p>目录是"终端 Schema 投影 + 平台内置登记"的并集（R2）。每个条目回答两个问题：
 * 这个动作<b>吃 / 吐什么值</b>（{@link ActionContract}），以及<b>平台从哪取它的实现</b>（{@link ContractSource}）。
 * 第二个问题只影响装配，不进配置、也不进校验错误。</p>
 *
 * @param contract 值契约
 * @param source   能力来源（terminal / platform / external）
 */
public record ContractEntry(
        ActionContract contract,
        ContractSource source
) {

    public ContractEntry {
        if (contract == null) {
            throw new IllegalArgumentException("契约不能为空");
        }
        if (source == null) {
            throw new IllegalArgumentException("来源不能为空");
        }
    }

    /** 动作名。 */
    public String action() {
        return contract.action();
    }
}
