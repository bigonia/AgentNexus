package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import org.springframework.stereotype.Component;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/** Only live, ownerless connections and their session-scoped claim credentials. */
@Component
@RequiredArgsConstructor
public class UnclaimedDeviceRegistry {
    private final JdbcTemplate jdbc;
    private final Map<String, Entry> devices = new HashMap<>();

    public synchronized void connected(String deviceId, String sessionId) {
        Entry current = devices.get(deviceId);
        if (current != null && sessionId.equals(current.profile().sessionId())) return;
        LocalDateTime now = LocalDateTime.now();
        devices.put(deviceId, new Entry(new DeviceProfile(deviceId, "device-" + deviceId,
                "ONLINE", "UNCLAIMED", null, now, sessionId, null, null, now, null, null),
                uniqueCode(), now.plusMinutes(15)));
    }

    public synchronized void disconnected(String deviceId, String sessionId) {
        Entry current = devices.get(deviceId);
        if (current != null && current.profile().sessionId().equals(sessionId)) devices.remove(deviceId);
    }

    public synchronized Optional<String> claimCode(String deviceId) {
        Entry current = devices.get(deviceId);
        if (current == null) return Optional.empty();
        if (!LocalDateTime.now().isBefore(current.expiresAt())) {
            current = new Entry(current.profile(), uniqueCode(), LocalDateTime.now().plusMinutes(15));
            devices.put(deviceId, current);
        }
        return Optional.of(current.code());
    }

    public synchronized List<DeviceProfile> list() {
        return devices.values().stream().map(Entry::profile).toList();
    }

    /** Serialize claim persistence with connection replacement and disconnect. */
    public synchronized DeviceProfile claim(String deviceId, String code, Function<DeviceProfile, DeviceProfile> persist) {
        Entry current = devices.get(deviceId);
        if (current == null) throw new IllegalArgumentException("device is offline or already claimed");
        if (code == null || !current.code().equalsIgnoreCase(code.trim())) {
            throw new IllegalArgumentException("invalid claim code");
        }
        if (!LocalDateTime.now().isBefore(current.expiresAt())) {
            throw new IllegalArgumentException("claim code expired");
        }
        DeviceProfile claimed = persist.apply(current.profile());
        devices.remove(deviceId);
        return claimed;
    }

    private static String newCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
    }

    private String uniqueCode() {
        String code;
        do { code = newCode(); } while (containsCode(code));
        return code;
    }

    private boolean containsCode(String code) {
        return devices.values().stream().anyMatch(entry -> entry.code().equals(code))
                || Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM sdui_device_claim_receipt WHERE code_hash=?)",
                        Boolean.class, ClaimService.hash(code)));
    }

    /** Resolve a single device without exposing the unclaimed inventory to the caller. */
    public synchronized DeviceProfile claimByCode(String code, Function<DeviceProfile, DeviceProfile> persist) {
        if (code == null || code.isBlank()) throw new IllegalArgumentException("请提供设备绑定码");
        Entry entry = devices.values().stream().filter(value -> value.code().equalsIgnoreCase(code.trim()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException("绑定码无效、设备离线或已被认领"));
        return claim(entry.profile().deviceId(), code, persist);
    }

    private record Entry(DeviceProfile profile, String code, LocalDateTime expiresAt) { }
}
