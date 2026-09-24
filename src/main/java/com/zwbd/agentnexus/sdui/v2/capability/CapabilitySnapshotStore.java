package com.zwbd.agentnexus.sdui.v2.capability;

import java.util.Optional;

/**
 * 能力快照的存放处（R25："能力快照必须留存（此前只有内存缓存）"）。
 *
 * <h2>落库要解决的到底是什么问题</h2>
 * <p>不是"省一次网络往返"，而是**设备离线时仍可配置与预检**。缓存只在内存里时，平台重启后
 * 每台设备都必须重新上传两份 Schema 才能被配置；而这台设备此刻可能正离线——
 * 于是用户看到的是"明明配过这台设备，平台却不知道它支持什么"，且没有任何办法补救，
 * 只能等设备上线。留存之后，离线配置与部署前预检都成立。</p>
 *
 * <h2>实现方必须守住的一条</h2>
 * <p>复用前必须用**取回的原始字节**重算 SHA-256 与声明的 hash 比对（指南 §3.1：
 * "只有缓存字节重新计算的 SHA-256 与 hello 中的 hash 一致时才能复用"）。
 * 因此实现的返回值必须是 {@link TerminalSchema}（它带着 {@code raw}），而不是解析后的 JSON——
 * 把原始字节丢掉，"能不能复用"就无从判断了。</p>
 */
public interface CapabilitySnapshotStore {

    /**
     * 按内容寻址取回一份 Schema。
     *
     * @return 不存在时返回空。**不要在这里做 hash 自证**——那是
     *         {@link CapabilityRegistryV2} 的职责，因为它同时要处理"自证失败该怎么记"
     */
    Optional<TerminalSchema> find(SchemaKind kind, String hash);

    /** 留存一份已校验通过的 Schema（原始字节 + 声明 hash）。重复写入同一 {@code (kind, hash)} 应幂等。 */
    void save(TerminalSchema schema);
}
