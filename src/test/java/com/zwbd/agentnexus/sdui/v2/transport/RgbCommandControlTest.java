package com.zwbd.agentnexus.sdui.v2.transport;

import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionTakenOverEvent;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RgbCommandControlTest {
    private final RgbCommandControl control = new RgbCommandControl();

    @Test
    void oldCleanupCannotTurnOffNewerLightEvenWhenNewSendIsUncertain() {
        var old = control.capture(() -> control.send("device", () -> true));
        control.send("device", () -> false);
        assertThat(control.ifCurrent("device", old.token(), () -> "off", () -> "skipped")).isEqualTo("skipped");
    }

    @Test
    void currentOwnerCanCleanUpAndAnotherDeviceDoesNotInvalidateIt() {
        var owner = control.capture(() -> control.send("device", () -> true));
        control.send("other", () -> true);
        assertThat(control.ifCurrent("device", owner.token(), () -> control.send("device", () -> true), () -> false)).isTrue();
        assertThat(control.ifCurrent("device", owner.token(), () -> "off", () -> "skipped")).isEqualTo("skipped");
    }

    @Test
    void connectionReplacementInvalidatesOldCleanup() {
        var owner = control.capture(() -> control.send("device", () -> true));
        control.takenOver(new DeviceConnectionTakenOverEvent("device", 1, 2));
        assertThat(control.ifCurrent("device", owner.token(), () -> "off", () -> "skipped")).isEqualTo("skipped");
    }
}
