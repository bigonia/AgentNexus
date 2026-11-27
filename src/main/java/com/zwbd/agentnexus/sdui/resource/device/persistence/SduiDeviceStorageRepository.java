package com.zwbd.agentnexus.sdui.resource.device.persistence;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface SduiDeviceStorageRepository extends JpaRepository<SduiDeviceStorageEntity, String> {
    /** Lock the stable parent row, including before the first storage snapshot exists. */
    @org.springframework.data.jpa.repository.Query(value = "select device_id from sdui_device where device_id = :deviceId and user_id = :owner for update", nativeQuery = true)
    Optional<String> lockOwnedDevice(@org.springframework.data.repository.query.Param("deviceId") String deviceId,
                                     @org.springframework.data.repository.query.Param("owner") String owner);

    Optional<SduiDeviceStorageEntity> findFirstByDeviceId(String deviceId);
}
