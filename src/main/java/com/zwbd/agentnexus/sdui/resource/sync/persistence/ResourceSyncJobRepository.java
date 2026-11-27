package com.zwbd.agentnexus.sdui.resource.sync.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Pageable;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import jakarta.persistence.LockModeType;

public interface ResourceSyncJobRepository extends JpaRepository<ResourceSyncJobEntity, String> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select j from ResourceSyncJobEntity j where j.id = :id")
    Optional<ResourceSyncJobEntity> findByIdForUpdate(@Param("id") String id);

    @Query("select j from ResourceSyncJobEntity j where j.deviceId = :deviceId and j.kind = 'transfer' "
            + "and j.sha256 = :sha256 and j.state in ('queued','running','paused','cancelling') order by j.createdAt desc")
    List<ResourceSyncJobEntity> findActiveTransfer(@Param("deviceId") String deviceId,
                                                    @Param("sha256") String sha256);
    boolean existsBySha256AndKindAndStateIn(String sha256, String kind, List<String> states);

    List<ResourceSyncJobEntity> findByDeviceIdOrderByCreatedAtDesc(String deviceId);
    List<ResourceSyncJobEntity> findTop10ByDeviceIdAndKindAndStateInOrderByCreatedAtDesc(
            String deviceId, String kind, List<String> states);
    List<ResourceSyncJobEntity> findByStateAndNextAttemptAtBefore(String state, LocalDateTime time);
    List<ResourceSyncJobEntity> findByStateAndLeaseUntilBefore(String state, LocalDateTime time);
    List<ResourceSyncJobEntity> findByDeviceIdAndStateAndLeaseUntilBefore(
            String deviceId, String state, LocalDateTime time);
    @Query("select j from ResourceSyncJobEntity j where "
            + "(j.state = 'queued' and (j.nextAttemptAt is null or j.nextAttemptAt <= :now)) "
            + "or (j.state in ('paused','cancelling') and j.nextAttemptAt is not null and j.nextAttemptAt <= :now) "
            + "order by j.createdAt asc")
    List<ResourceSyncJobEntity> findDue(@Param("now") LocalDateTime now, Pageable pageable);
    Optional<ResourceSyncJobEntity> findById(String id);
}
