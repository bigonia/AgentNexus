package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.sdui.device.persistence.DeviceConnectionLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;

import java.time.LocalDateTime;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import java.util.List;

public interface DeviceConnectionLogRepository extends JpaRepository<DeviceConnectionLog, Long> {

    @Modifying
    @Query(value = """
            INSERT INTO sdui_device_connection_log
                (user_id, device_id, event_type, session_id, ip_address, disconnect_reason, event_at, created_at)
            SELECT d.user_id, d.device_id, :eventType, :sessionId, :ipAddress, :disconnectReason, :eventAt, :eventAt
            FROM sdui_device d WHERE d.device_id = :deviceId
            """, nativeQuery = true)
    int insertForDevice(@Param("deviceId") String deviceId,
                        @Param("eventType") String eventType,
                        @Param("sessionId") String sessionId,
                        @Param("ipAddress") String ipAddress,
                        @Param("disconnectReason") String disconnectReason,
                        @Param("eventAt") LocalDateTime eventAt);

    Page<DeviceConnectionLog> findByDeviceIdOrderByEventAtDesc(String deviceId, Pageable pageable);

    List<DeviceConnectionLog> findByDeviceIdAndEventAtBetweenOrderByEventAtAsc(
            String deviceId, LocalDateTime start, LocalDateTime end);

    long countByDeviceIdAndEventType(String deviceId, String eventType);

    void deleteByDeviceId(String deviceId);

    @Query("SELECT d.disconnectReason AS disconnectReason, COUNT(d) AS eventCount FROM DeviceConnectionLog d " +
           "WHERE d.deviceId = :deviceId AND d.eventType = 'DISCONNECTED' " +
           "GROUP BY d.disconnectReason")
    List<DisconnectReasonCount> countDisconnectReasonsByDeviceId(@Param("deviceId") String deviceId);

    interface DisconnectReasonCount {
        String getDisconnectReason();
        Long getEventCount();
    }
}
