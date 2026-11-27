package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Optional;

/** HTTP adapter for board-level capability projections. */
@RestController
@RequestMapping("/api/v1/sdui/board-types")
@RequiredArgsConstructor
public class BoardTypeController {

    private final CapabilityManagementQuery capabilities;

    @GetMapping
    public ApiResponse<List<CapabilityManagementQuery.BoardProjection>> listBoards() {
        return ApiResponse.ok(capabilities.boards());
    }

    @GetMapping("/{board}")
    public ApiResponse<CapabilityManagementQuery.BoardProjection> getBoard(@PathVariable String board) {
        Optional<CapabilityManagementQuery.BoardProjection> detail = capabilities.board(board);
        return detail.map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "board not found: " + board));
    }

    @GetMapping("/{board}/actions")
    public ApiResponse<CapabilityManagementQuery.BoardActionCatalogProjection> actions(
            @PathVariable String board) {
        CapabilityManagementQuery.BoardDeviceSelection catalog = capabilities.boardDeviceSelection(board);
        if (!catalog.boardFound()) {
            return ApiResponse.error(40400, "board not found: " + board);
        }
        if (catalog.representativeDevice().isEmpty()) {
            return noDeviceForBoard(board);
        }
        String deviceId = catalog.representativeDevice().orElseThrow();
        return ApiResponse.ok(new CapabilityManagementQuery.BoardActionCatalogProjection(board, deviceId,
                catalog.online(), capabilities.actions(deviceId)));
    }

    @GetMapping("/{board}/triggers")
    public ApiResponse<CapabilityManagementQuery.BoardTriggerCatalogProjection> triggers(
            @PathVariable String board) {
        CapabilityManagementQuery.BoardDeviceSelection catalog = capabilities.boardDeviceSelection(board);
        if (!catalog.boardFound()) {
            return ApiResponse.error(40400, "board not found: " + board);
        }
        if (catalog.representativeDevice().isEmpty()) {
            return noDeviceForBoard(board);
        }
        String deviceId = catalog.representativeDevice().orElseThrow();
        return ApiResponse.ok(new CapabilityManagementQuery.BoardTriggerCatalogProjection(board, deviceId,
                catalog.online(), capabilities.triggers(deviceId)));
    }

    private static <T> ApiResponse<T> noDeviceForBoard(String board) {
        return ApiResponse.error(40400,
                "no device available for board: " + board + "。等待该板型设备完成能力同步。");
    }
}
