package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.common.web.ApiResponse;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceDetailResponse;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceResponse;
import com.zwbd.agentnexus.sdui.dto.DeviceConnectionHistoryResponse;
import com.zwbd.agentnexus.sdui.dto.TelemetryTrendsResponse;
import com.zwbd.agentnexus.sdui.dto.DeviceInventoryResponse;
import com.zwbd.agentnexus.sdui.dto.DeviceTelemetryPageResponse;
import com.zwbd.agentnexus.sdui.dto.UpdateSduiDeviceRequest;
import com.zwbd.agentnexus.sdui.device.service.DeviceDetailQueryService;
import com.zwbd.agentnexus.sdui.device.service.DeviceConnectionHistoryQueryService;
import com.zwbd.agentnexus.sdui.device.service.DeviceInventoryQueryService;
import com.zwbd.agentnexus.sdui.device.service.DeviceTelemetryQueryService;
import com.zwbd.agentnexus.sdui.device.service.SduiDeviceService;
import com.zwbd.agentnexus.sdui.device.service.TelemetryTrendService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;


/**
 * 设备台账 API。
 *
 * <p>只承载设备本身：身份、在线态、认领、遥测与连接历史。能力细节由能力域
 * 承担，命令/请求细节由调试域承担——本控制器不再做任何命令派发。</p>
 *
 * <p>在线态与能力都只有一个来源：v2 连接注册表与设备声明的能力 Schema。</p>
 *
 * <p>管理面边界见 {@code docs/sdui/PLATFORM_REFACTOR.md} §3；端点明细以本控制器和 OpenAPI 为准。</p>
 */
@RestController
@RequestMapping("/api/v1/sdui/devices")
@RequiredArgsConstructor
public class DeviceController {

    private final SduiDeviceService deviceService;
    private final DeviceDetailQueryService deviceDetail;
    private final DeviceInventoryQueryService inventory;
    private final TelemetryTrendService trendService;
    private final DeviceTelemetryQueryService telemetry;
    private final DeviceConnectionHistoryQueryService connectionHistory;

    // ── 设备列表 ──

    @GetMapping
    public ApiResponse<DeviceInventoryResponse> listDevices(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String registrationStatus,
            @RequestParam(required = false) String board,
            @RequestParam(required = false) String search,
            @RequestParam(defaultValue = "lastSeenAt") String sortBy,
            @RequestParam(defaultValue = "desc") String sortDir,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {

        return ApiResponse.ok(DeviceInventoryResponseMapper.from(inventory.query(status, registrationStatus, board,
                search, sortBy, sortDir, page, size)));
    }

    // ── 设备详情 ──

    @GetMapping("/{deviceId}")
    public ApiResponse<SduiDeviceDetailResponse> deviceDetail(@PathVariable String deviceId) {
        return deviceDetail.query(deviceId)
                .map(SduiDeviceDetailResponseMapper::from)
                .map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "device not found"));
    }

    @DeleteMapping("/{deviceId}")
    public ApiResponse<Void> deleteDevice(@PathVariable String deviceId) {
        deviceService.deleteDevice(deviceId);
        return ApiResponse.ok(null);
    }

    @PatchMapping("/{deviceId}")
    public ApiResponse<SduiDeviceResponse> updateDevice(@PathVariable String deviceId,
                                                 @Valid @RequestBody UpdateSduiDeviceRequest request) {
        if (!request.hasChanges()) {
            return ApiResponse.error(40000, "at least one of 'name' or 'notes' is required");
        }
        return ApiResponse.ok(SduiDeviceResponseMapper.from(
                deviceService.updateDevice(deviceId, request.name(), request.notes())));
    }

    // ── 遥测 ──

    @GetMapping("/{deviceId}/telemetry")
    public ApiResponse<DeviceTelemetryPageResponse> telemetry(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(DeviceTelemetryResponseMapper.from(telemetry.page(deviceId, page, size)));
    }

    @GetMapping("/{deviceId}/telemetry/trends")
    public ApiResponse<TelemetryTrendsResponse> telemetryTrends(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "24h") String range,
            @RequestParam(defaultValue = "auto") String bucket,
            @RequestParam(defaultValue = "all") String metrics) {
        return ApiResponse.ok(TelemetryTrendsResponseMapper.from(
                trendService.buildTrends(deviceId, range, bucket, metrics)));
    }

    // ── 连接历史 ──

    @GetMapping("/{deviceId}/connection-log")
    public ApiResponse<DeviceConnectionHistoryResponse> connectionLog(
            @PathVariable String deviceId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return connectionHistory.query(deviceId, page, size)
                .map(DeviceConnectionHistoryResponseMapper::from)
                .map(ApiResponse::ok)
                .orElseGet(() -> ApiResponse.error(40400, "device not found"));
    }
}
