package com.zwbd.agentnexus.security;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.device.persistence.SduiDeviceRepository;
import com.zwbd.agentnexus.sdui.device.service.SduiDeviceService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;

/** Closing a user revokes access and releases devices, while retaining private records under the old owner. */
@Service
public class PlatformUserLifecycleService {
    private final PlatformUserService users;
    private final AgentTokenService tokens;
    private final SduiDeviceRepository devices;
    private final SduiDeviceService management;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public PlatformUserLifecycleService(PlatformUserService users, AgentTokenService tokens, SduiDeviceRepository devices,
            SduiDeviceService management, JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.users = users;
        this.tokens = tokens;
        this.devices = devices;
        this.management = management;
        this.jdbc = jdbc;
        this.transactions = new TransactionTemplate(manager);
        this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @org.springframework.transaction.annotation.Transactional
    public Map<String, Object> create(String name) {
        var user = users.create(name);
        var credential = tokens.reset(user.id());
        return Map.of("user", users.require(user.id()), "credential", credential);
    }

    public Map<String, Object> close(String userId) {
        users.require(userId);
        String previous = GlobalContext.getUserId();
        GlobalContext.set(GlobalContext.KEY_USER_ID, userId);
        try {
            return transactions.execute(status -> {
                if (users.require(userId).closedAt() != null) return Map.of("closed", true, "alreadyClosed", true);
                users.update(userId, null, false);
                var owned = devices.findByOwnerUserId(userId);
                for (var device : owned) management.deleteDevice(device.getDeviceId());
                for (var token : tokens.list(userId)) tokens.revoke(userId, (String) token.get("id"));
                jdbc.update("UPDATE platform_user SET closed_at=CURRENT_TIMESTAMP,updated_at=CURRENT_TIMESTAMP WHERE id=?", userId);
                return Map.of("closed", true, "releasedDeviceCount", owned.size(), "privateResources", "retained_inaccessible",
                        "physicalCleanupConfirmed", false);
            });
        } finally { GlobalContext.set(GlobalContext.KEY_USER_ID, previous); }
    }
}
