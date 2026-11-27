package com.zwbd.agentnexus.sdui.resource.catalog.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.util.List;
import java.util.Optional;

public interface SduiResourceRepository extends JpaRepository<SduiResourceEntity, String> {
    /** Use a tenant-qualified query even for direct ID reads (EntityManager.find bypasses query filters). */
    @Override
    default Optional<SduiResourceEntity> findById(String id) {
        return findByIdAndUserId(id, com.zwbd.agentnexus.common.web.GlobalContext.getUserId());
    }

    // Bind the current tenant on every call. A static SpEL expression can be
    // evaluated and cached before an asynchronous worker installs its tenant.
    @Query("select resource from SduiResourceEntity resource where resource.id = :id "
            + "and resource.userId = :userId")
    Optional<SduiResourceEntity> findByIdAndUserId(@Param("id") String id, @Param("userId") String userId);

    List<SduiResourceEntity> findAllByOrderByUpdatedAtDesc();
    List<SduiResourceEntity> findAllByTypeOrderByUpdatedAtDesc(String type);
    List<SduiResourceEntity> findAllBySha256In(List<String> hashes);
    Optional<SduiResourceEntity> findBySha256(String sha256);
    boolean existsBySha256(String sha256);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SduiResourceEntity r where r.id = :id")
    Optional<SduiResourceEntity> findByIdForUpdate(@Param("id") String id);
}
