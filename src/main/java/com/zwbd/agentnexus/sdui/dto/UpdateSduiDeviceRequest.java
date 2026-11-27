package com.zwbd.agentnexus.sdui.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Optional mutable device profile fields. */
public record UpdateSduiDeviceRequest(
        @Pattern(regexp = ".*\\S.*", message = "name must not be blank")
        @Size(max = 255, message = "name must be at most 255 characters")
        String name,
        String notes) {

    public boolean hasChanges() {
        return name != null || notes != null;
    }
}
