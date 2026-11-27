package com.zwbd.agentnexus.sdui.v2.business;

/** business.reset 即将下发；设备相关出站数据应先停止进入队列。 */
public record BusinessResetRequestedEvent(String deviceId) { }
