package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.CapabilitySnapshotEntity;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * 能力快照仓库，主键是内容寻址的 {@code (kind, hash)}。
 */
public interface CapabilitySnapshotRepository
        extends JpaRepository<CapabilitySnapshotEntity, CapabilitySnapshotEntity.Key> {
}
