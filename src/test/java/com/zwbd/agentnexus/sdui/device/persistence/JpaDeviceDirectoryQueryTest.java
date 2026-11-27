package com.zwbd.agentnexus.sdui.device.persistence;

import com.zwbd.agentnexus.common.web.GlobalContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JpaDeviceDirectoryQueryTest {

    private final SduiDeviceRepository devices = mock(SduiDeviceRepository.class);
    private final com.zwbd.agentnexus.sdui.device.service.UnclaimedDeviceRegistry registry = new com.zwbd.agentnexus.sdui.device.service.UnclaimedDeviceRegistry(mock(org.springframework.jdbc.core.JdbcTemplate.class));
    private final JpaDeviceDirectoryQuery query = new JpaDeviceDirectoryQuery(devices, registry);

    @AfterEach
    void clearTenant() {
        GlobalContext.clear();
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    void directoryQueriesAreTenantScopedAndReturnNoPersistenceSecrets() {
        GlobalContext.set(GlobalContext.KEY_USER_ID, "alice");
        SduiDevice owned = device("device-alice", "alice");
        when(devices.findByOwnerUserId("alice")).thenReturn(java.util.List.of(owned));
        when(devices.findById("device-bob")).thenReturn(Optional.of(device("device-bob", "bob")));

        var listed = query.listOwned();

        assertEquals(1, listed.size());
        assertEquals("device-alice", listed.get(0).deviceId());
        assertFalse(listed.get(0).toString().contains("secret"));
        assertTrue(query.findOwned("device-bob").isEmpty());
    }

    @Test
    void missingContextUsesTheExplicitDefaultTenantScope() {
        GlobalContext.clear();
        when(devices.findByOwnerUserId(GlobalContext.DEFAULT_USER_ID))
                .thenReturn(java.util.List.of(device("device-default", GlobalContext.DEFAULT_USER_ID)));
        when(devices.findById("device-default"))
                .thenReturn(Optional.of(device("device-default", GlobalContext.DEFAULT_USER_ID)));

        assertEquals("device-default", query.listOwned().get(0).deviceId());
        assertTrue(query.findOwned("device-default").isPresent());
    }

    @Test
    void unclaimedDiscoveryUsesOwnerlessQueryAndDoesNotExposeClaimCode() {
        registry.connected("new-device", "session");
        assertTrue(query.listUnclaimed().isEmpty());
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("admin", null,
                        java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_ADMIN"))));
        var result = query.listUnclaimed();
        assertEquals("new-device", result.get(0).deviceId());
        assertEquals("UNCLAIMED", result.get(0).registrationStatus());
        assertFalse(result.get(0).toString().contains("private-code"));
    }

    @Test
    void ownershipReadRemainsAvailableToDeviceTenantAndOrchestrationPorts() {
        when(devices.findById("device-1")).thenReturn(Optional.of(device("device-1", "owner-1")));

        assertEquals("owner-1", query.findOwnership("device-1").orElseThrow().ownerUserId());
    }

    private static SduiDevice device(String id, String owner) {
        SduiDevice device = new SduiDevice();
        device.setDeviceId(id);
        device.setOwnerUserId(owner);
        device.setName(id);
        device.setRegistrationStatus("CLAIMED");
        return device;
    }
}
