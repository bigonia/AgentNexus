package com.zwbd.agentnexus.sdui.capability.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 能力快照仓库，主键是内容寻址的 {@code (kind, hash)}。
 */
public interface CapabilitySnapshotRepository
        extends JpaRepository<CapabilitySnapshotEntity, CapabilitySnapshotEntity.Key> {
}
