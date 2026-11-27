package com.zwbd.agentnexus.sdui.controller;

import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryPage;
import com.zwbd.agentnexus.sdui.device.model.DeviceTelemetryView;
import com.zwbd.agentnexus.sdui.dto.DeviceTelemetryPageResponse;
import com.zwbd.agentnexus.sdui.dto.SduiDeviceTelemetryResponse;

final class DeviceTelemetryResponseMapper {
    private DeviceTelemetryResponseMapper() { }

    static DeviceTelemetryPageResponse from(DeviceTelemetryPage page) {
        return new DeviceTelemetryPageResponse(page.content().stream()
                .map(DeviceTelemetryResponseMapper::from).toList(), page.page(), page.size(),
                page.totalElements(), page.totalPages(), page.first(), page.last(), page.empty());
    }

    static SduiDeviceTelemetryResponse from(DeviceTelemetryView view) {
        return SduiDeviceTelemetryResponse.builder().id(view.id()).deviceId(view.deviceId())
                .wifiRssi(view.wifiRssi()).ip(view.ip()).temperature(view.temperature())
                .freeHeapInternal(view.freeHeapInternal()).largestHeapInternal(view.largestHeapInternal())
                .freeHeapDma(view.freeHeapDma()).largestHeapDma(view.largestHeapDma())
                .freeHeapPsram(view.freeHeapPsram()).largestHeapPsram(view.largestHeapPsram())
                .freeHeapTotal(view.freeHeapTotal()).fragInternalPct(view.fragInternalPct())
                .fragDmaPct(view.fragDmaPct()).fragPsramPct(view.fragPsramPct()).uptimeS(view.uptimeS())
                .powerSupported(view.powerSupported()).batteryMv(view.batteryMv()).batteryPct(view.batteryPct())
                .charging(view.charging()).extPowerPresent(view.extPowerPresent()).extPowerCtrl(view.extPowerCtrl())
                .extPowerOn(view.extPowerOn()).createdAt(view.createdAt()).build();
    }
}
