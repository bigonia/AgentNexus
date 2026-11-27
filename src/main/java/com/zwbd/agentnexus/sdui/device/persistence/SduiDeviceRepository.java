package com.zwbd.agentnexus.sdui.device.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;

public interface SduiDeviceRepository extends JpaRepository<SduiDevice, String> {
    interface ConnectionStateProjection {
        String getDeviceId();
        String getSessionId();
        String getStatus();
    }

    @Query(value = "SELECT device_id AS \"deviceId\", session_id AS \"sessionId\", status AS status "
            + "FROM sdui_device WHERE upper(status) = 'ONLINE' AND session_id IS NOT NULL", nativeQuery = true)
    java.util.List<ConnectionStateProjection> onlineConnectionStates();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from SduiDevice d where d.deviceId = :deviceId")
    Optional<SduiDevice> findByIdForUpdate(@Param("deviceId") String deviceId);

    List<SduiDevice> findByOwnerUserId(String ownerUserId);

    List<SduiDevice> findByOwnerUserIdAndDeviceIdIn(String ownerUserId, Collection<String> deviceIds);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE sdui_device
            SET status = 'OFFLINE', session_id = NULL, last_seen_at = :now,
                total_uptimes = coalesce(total_uptimes, 0) + CASE
                    WHEN connected_at IS NULL THEN 0
                    ELSE GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (:now - connected_at)))::BIGINT)
                END
            WHERE device_id = :deviceId
              AND (:sessionId IS NULL OR session_id = :sessionId)
            """, nativeQuery = true)
    int markDisconnectedIfCurrent(@Param("deviceId") String deviceId,
                                  @Param("sessionId") String sessionId,
                                  @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE sdui_device
            SET status = 'OFFLINE', session_id = NULL,
                total_uptimes = coalesce(total_uptimes, 0) + CASE
                    WHEN connected_at IS NULL THEN 0
                    ELSE GREATEST(0, FLOOR(EXTRACT(EPOCH FROM (coalesce(last_seen_at, :now) - connected_at)))::BIGINT)
                END
            WHERE device_id = :deviceId AND session_id = :sessionId AND upper(status) = 'ONLINE'
            """, nativeQuery = true)
    int markDisconnectedAfterRestart(@Param("deviceId") String deviceId,
                                     @Param("sessionId") String sessionId,
                                     @Param("now") LocalDateTime now);
    @Modifying
    @Query("""
            UPDATE SduiDevice d SET d.lastSeenAt = :now
            WHERE d.deviceId = :deviceId AND d.sessionId = :sessionId AND d.status = 'ONLINE'
            """)
    int touchCurrentSession(@Param("deviceId") String deviceId,
                            @Param("sessionId") String sessionId,
                            @Param("now") LocalDateTime now);

}
