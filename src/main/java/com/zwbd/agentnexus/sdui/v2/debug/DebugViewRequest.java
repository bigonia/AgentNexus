package com.zwbd.agentnexus.sdui.v2.debug;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.List;
import java.util.Map;

/** Typed metadata for opening one mutually exclusive device view. */
public record DebugViewRequest(String mode, Map<String, Object> section,
                               @JsonProperty("scene_id") String sceneId,
                               Integer width, Integer height, List<Integer> palette, Integer maxFps) { }
