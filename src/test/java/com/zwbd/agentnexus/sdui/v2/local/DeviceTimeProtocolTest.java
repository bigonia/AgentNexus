package com.zwbd.agentnexus.sdui.v2.local;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeviceTimeProtocolTest {
    @Test
    void anchorsUtcAtDeviceSendTimeAndSubtractsDeviceProcessing() {
        var sample = DeviceTimeService.calculate("sync", "boot", 1000, 0,
                1120, 120_000_000, 20, 40, 5);
        assertEquals(1070, sample.utc());
        assertEquals(40, sample.anchor());
        assertEquals(100, sample.rtt());
        assertEquals(57, sample.uncertainty());
    }

    @Test
    void rejectsClockJumpHighRttAndNegativeNetworkElapsed() {
        assertThrows(IllegalArgumentException.class, () -> DeviceTimeService.calculate(
                "s", "b", 1000, 0, 2000, 100_000_000, 20, 30, 5));
        assertThrows(IllegalArgumentException.class, () -> DeviceTimeService.calculate(
                "s", "b", 1000, 0, 1600, 600_000_000, 20, 30, 5));
        assertThrows(IllegalArgumentException.class, () -> DeviceTimeService.calculate(
                "s", "b", 1000, 0, 1010, 10_000_000, 20, 40, 5));
    }
}
