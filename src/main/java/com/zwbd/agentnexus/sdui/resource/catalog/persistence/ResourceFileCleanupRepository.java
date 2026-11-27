package com.zwbd.agentnexus.sdui.resource.catalog.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface ResourceFileCleanupRepository extends JpaRepository<ResourceFileCleanupEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from ResourceFileCleanupEntity c where c.userId = :userId and c.storageKey = :storageKey")
    Optional<ResourceFileCleanupEntity> findForUpdate(@Param("userId") String userId,
                                                      @Param("storageKey") String storageKey);

    @Query("select distinct c.userId from ResourceFileCleanupEntity c")
    List<String> findUserIds();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<ResourceFileCleanupEntity> findByUserIdAndNextAttemptAtBeforeOrderByCreatedAt(
            String userId, LocalDateTime before);
}
