package com.zwbd.agentnexus.sdui.v2.debug;

import com.zwbd.agentnexus.sdui.capability.contract.CapabilityManagementQuery;
import com.zwbd.agentnexus.sdui.v2.protocol.V2Names;

import java.util.List;
import java.util.Map;

/** Platform-owned debug use cases. Wire command names never form part of the public catalog. */
public final class DebugOperationCatalog {
    public static final class Rejected extends IllegalArgumentException {
        public Rejected(String message) { super(message); }
    }

    public record Parameter(String name, String type, boolean required, Integer min, Integer max, List<String> values) { }
    public record Operation(String name, String label, boolean dangerous, List<Parameter> params) { }
    record Definition(Operation operation, String command) { }

    private static Parameter integer(String name, int max) {
        return new Parameter(name, "integer", true, 0, max, List.of());
    }
    private static Definition define(String id, String label, boolean dangerous, String command, Parameter... params) {
        return new Definition(new Operation(id, label, dangerous, List.of(params)), command);
    }

    private static final List<Definition> DEFINITIONS = List.of(
            define("debug.display.info", "查询屏幕信息", false, V2Names.DISPLAY_INFO_GET),
            define("debug.theme.apply", "设置原生主题", false, V2Names.DISPLAY_THEME_SET,
                    integer("background", 0xffffff), integer("primary", 0xffffff),
                    integer("muted", 0xffffff), integer("accent", 0xffffff)),
            define("debug.volume.set", "设置音量", false, V2Names.SYSTEM_VOLUME_SET, integer("value", 100)),
            define("debug.brightness.set", "设置亮度", false, V2Names.SYSTEM_BRIGHTNESS_SET, integer("value", 100)),
            define("debug.device.restart", "重启终端", true, V2Names.SYSTEM_REBOOT),
            define("debug.recording.set", "录音", false, V2Names.AUDIO_CAPTURE_START,
                    new Parameter("active", "boolean", true, null, null, List.of())),
            define("debug.playback.status", "查询网络播放状态", false, V2Names.AUDIO_PLAYBACK_STATUS),
            define("debug.playback.stop", "停止播放", false, V2Names.AUDIO_STOP),
            define("debug.light.apply", "应用灯光", false, "feedback.rgb.set",
                    integer("r", 255), integer("g", 255), integer("b", 255), integer("brightness", 100),
                    new Parameter("mode", "string", true, null, null, List.of("solid", "blink", "breathe", "rainbow", "chase"))),
            define("debug.light.frame", "设置逐灯单帧", false, "feedback.rgb.frame.set",
                    new Parameter("pixels", "array", true, null, null, List.of()),
                    new Parameter("brightness", "integer", false, 0, 100, List.of())),
            define("debug.light.sequence.play", "播放灯光序列", false, "feedback.rgb.sequence.play",
                    new Parameter("frames", "array", true, null, null, List.of()),
                    new Parameter("brightness", "integer", false, 0, 100, List.of()),
                    new Parameter("repeat", "integer", false, 0, 65535, List.of()),
                    new Parameter("end_action", "string", false, null, null, List.of("hold", "off"))),
            define("debug.light.sequence.stop", "停止灯光序列", false, "feedback.rgb.sequence.stop",
                    new Parameter("end_action", "string", false, null, null, List.of("hold", "off"))),
            define("debug.light.off", "关闭灯光", false, "feedback.rgb.off"),
            define("debug.storage.format", "格式化 SD 卡", true, V2Names.STORAGE_FORMAT,
                    new Parameter("confirm", "string", true, null, null, List.of("erase_all"))));

    Definition require(String name) {
        return DEFINITIONS.stream().filter(d -> d.operation().name().equals(name)).findFirst()
                .orElseThrow(() -> new Rejected("不支持的调试操作"));
    }

    private boolean supported(Definition definition, CapabilityManagementQuery capabilities, String deviceId) {
        // Formatting is a fixed recovery use case, available even when SD/schema synchronization failed.
        // Ownership, connectivity, explicit confirmation and the terminal's final result are still mandatory.
        if (definition.command().equals(V2Names.STORAGE_FORMAT)) return true;
        if (definition.operation().name().equals("debug.recording.set")) {
            return List.of(V2Names.AUDIO_CAPTURE_START, V2Names.AUDIO_CAPTURE_STOP).stream().allMatch(command ->
                    capabilities.actions(deviceId).stream().anyMatch(a -> a.name().equals(command) && a.usableInRequest()));
        }
        return capabilities.actions(deviceId).stream().anyMatch(a -> a.name().equals(definition.command())
                && a.usableInRequest());
    }

    public List<Operation> available(CapabilityManagementQuery capabilities, String deviceId) {
        return DEFINITIONS.stream().filter(d -> supported(d, capabilities, deviceId))
                .map(Definition::operation).toList();
    }

    Definition validate(String name, Map<String, Object> params,
                        CapabilityManagementQuery capabilities, String deviceId) {
        Definition definition = require(name);
        if (!supported(definition, capabilities, deviceId)) throw new Rejected("终端不支持此调试操作");
        List<Parameter> fields = definition.operation().params();
        if (params.keySet().stream().anyMatch(key -> fields.stream().noneMatch(p -> p.name().equals(key)))
                || fields.stream().anyMatch(p -> p.required() && !params.containsKey(p.name()))) {
            throw new Rejected("调试操作参数不匹配");
        }
        for (Parameter field : fields) {
            if (!params.containsKey(field.name())) continue;
            Object raw = params.get(field.name());
            if (field.type().equals("array")) {
                if (!(raw instanceof List<?> items) || items.isEmpty()) throw new Rejected("参数 " + field.name() + " 必须为非空数组");
            } else if (field.type().equals("integer")) {
                if (!(raw instanceof Number number) || !Double.isFinite(number.doubleValue())
                        || number.doubleValue() != Math.rint(number.doubleValue())
                        || number.doubleValue() < field.min() || number.doubleValue() > field.max()) {
                    throw new Rejected("参数 " + field.name() + " 必须为 " + field.min() + "–" + field.max() + " 的整数");
                }
            } else if (field.type().equals("boolean")) {
                if (!(raw instanceof Boolean)) throw new Rejected("参数 " + field.name() + " 必须为布尔值");
            } else if (!(raw instanceof String text) || !field.values().contains(text)) {
                throw new Rejected("参数 " + field.name() + " 不在允许的选项内");
            }
        }
        // Platform limits are fixed; honor any tighter bounds declared by this terminal as well.
        capabilities.actions(deviceId).stream().filter(a -> a.name().equals(definition.command()))
                .findFirst().ifPresent(action -> {
                    for (var parameter : action.params()) {
                        Object value = params.get(parameter.name());
                        if (value instanceof Number number && (parameter.min() != null && number.doubleValue() < parameter.min()
                                || parameter.max() != null && number.doubleValue() > parameter.max())) {
                            throw new Rejected("参数 " + parameter.name() + " 超出终端允许范围");
                        }
                        if (value != null && parameter.values() != null && !parameter.values().isEmpty()
                                && parameter.values().stream().noneMatch(option -> String.valueOf(option).equals(String.valueOf(value)))) {
                            throw new Rejected("参数 " + parameter.name() + " 不在终端允许的选项内");
                        }
                    }
                });
        return definition;
    }
}
