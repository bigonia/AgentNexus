package com.zwbd.agentnexus.sdui.dto;

import java.util.List;

/** Filtered and paged tenant device inventory. */
public record DeviceInventoryResponse(
        int totalCount,
        int onlineCount,
        int offlineCount,
        int page,
        int size,
        List<DeviceInventoryItem> items) {
    public DeviceInventoryResponse {
        items = List.copyOf(items);
    }
}
