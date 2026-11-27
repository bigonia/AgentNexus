package com.zwbd.agentnexus.sdui.orchestration.deploy;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/** Per-device outcome within a multi-device deployment. */
public enum DeviceDeploymentState {
    OK("ok"),
    FAILED("failed"),
    SKIPPED("skipped"),
    INSTALLING("installing"),
    UNINSTALL_PENDING("uninstall_pending"),
    UNINSTALLED("uninstalled"),
    UNINSTALL_FAILED("uninstall_failed"),
    UNINSTALL_SKIPPED("uninstall_skipped");

    private final String value;

    DeviceDeploymentState(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    public boolean isUninstallState() {
        return this == UNINSTALL_PENDING || this == UNINSTALLED
                || this == UNINSTALL_FAILED || this == UNINSTALL_SKIPPED;
    }

    public boolean isUninstalled() {
        return this == UNINSTALLED;
    }

    @JsonCreator
    public static DeviceDeploymentState fromValue(String value) {
        for (DeviceDeploymentState state : values()) {
            if (state.value.equals(value)) {
                return state;
            }
        }
        throw new IllegalArgumentException("Unknown deployment device state: " + value);
    }
}
