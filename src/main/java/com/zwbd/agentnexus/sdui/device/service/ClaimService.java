package com.zwbd.agentnexus.sdui.device.service;

import com.zwbd.agentnexus.security.PlatformUserService;
import com.zwbd.agentnexus.sdui.device.contract.DeviceManagementStore;
import com.zwbd.agentnexus.sdui.device.persistence.DeviceProfileMapper;
import com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.device.model.DeviceProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ClaimService {
    private final DeviceManagementStore devices;
    private final UnclaimedDeviceRegistry unclaimed;
    private final PlatformUserService users;
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final SduiDeviceRepository directory;

    private final java.util.Map<String, Attempt> attempts = new java.util.concurrent.ConcurrentHashMap<>();
    private record Attempt(long startedAt, int count) { }

    public DeviceProfile claimByCode(String code, String deviceName, String userId) {
        if (code == null || !code.trim().matches("[a-fA-F0-9]{6}")) throw new IllegalArgumentException("绑定码为6位十六进制字符");
        limitAttempts(userId);
        String hash = hash(code.trim().toUpperCase(java.util.Locale.ROOT));
        var recovered = jdbc.query("SELECT device_id FROM sdui_device_claim_receipt WHERE user_id=? AND code_hash=?",
                (rs, row) -> rs.getString(1), userId, hash).stream().findFirst()
                .flatMap(directory::findById).filter(device -> userId.equals(device.getOwnerUserId()));
        if (recovered.isPresent()) return DeviceProfileMapper.from(recovered.get());
        return unclaimed.claimByCode(code, profile -> new TransactionTemplate(transactions).execute(status -> {
            users.requireEnabledForUpdate(userId);
            DeviceProfile claimed = devices.createClaimed(profile, userId, deviceName);
            jdbc.update("INSERT INTO sdui_device_claim_receipt(user_id,code_hash,device_id) VALUES (?,?,?)",
                    userId, hash, claimed.deviceId());
            return claimed;
        }));
    }

    private void limitAttempts(String userId) {
        long now = System.currentTimeMillis();
        Attempt attempt = attempts.compute(userId, (key, previous) -> previous == null || now - previous.startedAt() >= 60_000
                ? new Attempt(now, 1) : new Attempt(previous.startedAt(), previous.count() + 1));
        if (attempt.count() > 10) throw new IllegalStateException("认领请求过于频繁，请一分钟后重试");
        if (attempts.size() > 1000) attempts.entrySet().removeIf(entry -> now - entry.getValue().startedAt() >= 60_000);
    }

    static String hash(String code) {
        try { return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest(code.getBytes(java.nio.charset.StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

}
