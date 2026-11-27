package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;

import java.util.Optional;

/** Tenant-scoped editable business definitions. Runtime deployments own their independent snapshots. */
public interface BusinessDefinitionStore {

    /**
     * 一次保存的结果。
     *
     * @param definition 落库后的定义（即 {@code save} 的入参经过编解码往返后的形态）
     * @param version    内部编辑修订号，只用于并发覆盖保护，不用于部署回溯
     */
    record Stored(BusinessDefinition definition, int revision) {
    }

    /**
     * 保存或覆盖唯一的当前定义。每次保存通过内部编辑修订号避免并发覆盖。
     *
     * <p>新建时修订号为 1；已存在时在当前修订号上自增。此序号不保留历史内容，部署运行只依赖部署自身快照。</p>
     *
     * @param source 保存入口来源（当前为 {@code api} 或 {@code editor}）
     */
    Stored save(BusinessDefinition definition, String source, int expectedRevision);

    /** 当前定义及其并发保护修订号；不存在时为空。 */
    Optional<Stored> find(String businessId);

    /** 全部定义，按更新时间倒序。编辑器列表用。 */
    java.util.List<Stored> list();

    /** 删除当前定义。已部署过的业务不应被删除，由调用方把关。 */
    boolean delete(String businessId);
}
