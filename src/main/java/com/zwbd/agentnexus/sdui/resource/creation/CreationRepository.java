package com.zwbd.agentnexus.sdui.resource.creation;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;

public interface CreationRepository extends JpaRepository<CreationEntity, String> {
    Optional<CreationEntity> findByIdAndUserId(String id, String userId);
    Optional<CreationEntity> findByRequestIdAndUserId(String requestId, String userId);
    List<CreationEntity> findByUserIdOrderByCreatedAtDescIdDesc(String userId, Pageable pageable);
    List<CreationEntity> findByUserIdAndKindOrderByCreatedAtDescIdDesc(String userId, String kind, Pageable pageable);
}
