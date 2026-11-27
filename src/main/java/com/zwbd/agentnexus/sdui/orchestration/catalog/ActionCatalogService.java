package com.zwbd.agentnexus.sdui.orchestration.catalog;

import com.zwbd.agentnexus.sdui.orchestration.contract.ActionCatalog;
import com.zwbd.agentnexus.sdui.orchestration.contract.ActionContract;
import com.zwbd.agentnexus.sdui.orchestration.contract.ContractEntry;
import com.zwbd.agentnexus.sdui.orchestration.contract.ContractSource;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceActionCatalog;
import com.zwbd.agentnexus.sdui.capability.contract.DeviceCapabilities;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.validate.ActionContractSource;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 环节模型的能力目录（M7.2）：终端 Schema 投影 + 平台内置登记的<b>统一出口</b>。
 *
 * <p>本类面向环节模型的<b>动作名</b>
 * （{@code ai.stt} / {@code ai.tts} / {@code feedback.rgb.set} / {@code audio.play}……）。</p>
 *
 * <h2>目录从哪来（R2 / R3）</h2>
 * <p>目录是两处真值的并集，不新引入第三份：</p>
 * <ul>
 *   <li><b>终端 Schema 投影</b>（{@link ContractSource#TERMINAL}）：设备经
 *       {@link DeviceCapabilities} 声明的动作清单。终端 Schema 只声明动作名 + 参数约束
 *       （{@code usableIn} / {@code enum} 取值域），<b>不含值契约</b>——所以这些条目的
 *       {@code in}/{@code out} 为空表（"不知道"不假装成"没有"，见 {@link ActionContract}）。</li>
 *   <li><b>平台内置登记</b>（{@link ContractSource#PLATFORM}）：平台自带实现的动作，本期是
 *       {@code ai.stt} / {@code ai.tts} 两条转换。它们的值契约有真值——{@link PlatformActionContracts}
 *       已经逐字写下了业务模型 §5.5 的入参与产出。</li>
 *   <li><b>外部服务</b>（{@link ContractSource#EXTERNAL}）：可替换项，经 provider 调用层。
 *       本期没有外部服务被硬编码进目录——它们是运行时装配，不是目录条目。</li>
 * </ul>
 *
 * <h2>来源不进配置（R3）</h2>
 * <p>目录条目带 {@code source}，但它只用于平台内部装配（从哪取实现）与调试面展示。
 * 校验、编辑器的可用项列表、错误提示都<b>不区分来源</b>——用户配的是"平台能做什么"，不是"由谁提供"。</p>
 *
 * <h2>与校验器的衔接</h2>
 * <p>本类实现 {@link ActionContractSource}，因此 {@code BusinessConfigChecker} 无需改动就能
 * 从"完整目录"读值契约——这正是 M4 抽端口时预留的（{@code ActionContractSource} 的 javadoc：
 * "M7 补齐后换实现或用组合，校验器一行不改"）。平台内置动作的 {@code in}/{@code out}
 * 与 {@link PlatformActionContracts} 同源，终端动作的 {@code in}/{@code out} 为空（跳过类型判定）。</p>
 */
@Service
public class ActionCatalogService implements ActionCatalog, ActionContractSource, DeviceActionCatalog {

    private final PlatformActionContracts platformContracts;

    public ActionCatalogService(PlatformActionContracts platformContracts) {
        this.platformContracts = platformContracts;
    }

    // ── 目录视图 ────────────────────────────────────────────────────────────

    /**
     * 一台设备的完整动作目录：终端 Schema 投影 ∪ 平台内置登记。
     *
     * @param schema 设备能力 Schema；{@code null} 表示尚未同步，目录里只剩平台内置动作
     */
    public List<ContractEntry> catalogFor(DeviceCapabilities schema) {
        List<ContractEntry> entries = new ArrayList<>();
        entries.addAll(platformEntries());
        entries.addAll(terminalEntries(schema));
        for (String capability : schema == null ? CapabilityPackaging.BUSINESS_ACTIONS : CapabilityPackaging.businessRecipes(schema)) {
            entries.add(packagedEntry(capability));
        }
        return entries;
    }

    /** Device-facing action projection enriched with the matching orchestration contract documentation. */
    public List<DeviceAction> deviceActions(DeviceCapabilities schema) {
        if (schema == null || schema.actions() == null) {
            return List.of();
        }
        List<DeviceAction> actions = new ArrayList<>();
        for (DeviceCapabilities.Action action : schema.actions()) {
            ActionDocumentation docs = entryOf(schema, action.name())
                    .map(entry -> documentation(schema, entry)).orElse(null);
            List<ParameterDocumentation> params = action.params() == null ? List.of()
                    : action.params().stream().map(param -> new ParameterDocumentation(
                            param.name(), param.type(), param.required(), param.min(), param.max(), null,
                            param.values() == null || param.values().isEmpty() ? null : param.values())).toList();
            actions.add(new DeviceAction(action.name(),
                    action.usableIn() == null ? List.of() : action.usableIn(),
                    action.usableInBinding(), action.usableIn() != null && action.usableIn().contains("request"),
                    params, docs == null ? null : docs.description(),
                    docs == null ? null : docs.parameters()));
        }
        return actions;
    }

    /** 平台内置动作（不依赖设备 Schema，任何设备都可用）。 */
    public List<ContractEntry> platformEntries() {
        List<ContractEntry> entries = new ArrayList<>();
        for (String action : platformContracts.actions()) {
            entries.add(new ContractEntry(platformContract(action), ContractSource.PLATFORM));
        }
        return entries;
    }

    /** 终端 Schema 的动作投影（值契约未知，in/out 为空表）。 */
    public List<ContractEntry> terminalEntries(DeviceCapabilities schema) {
        if (schema == null || schema.actions() == null) {
            return List.of();
        }
        List<ContractEntry> entries = new ArrayList<>();
        for (DeviceCapabilities.Action action : schema.actions()) {
            entries.add(new ContractEntry(
                    new ActionContract(action.name(), ActionContract.ROLE_EXECUTOR, null,
                            Map.of(), Map.of(), null, List.of(), false),
                    ContractSource.TERMINAL));
        }
        return entries;
    }

    /** 按动作名查一条契约（终端或平台内置）。 */
    public Optional<ActionContract> contract(String action) {
        if (action == null) {
            return Optional.empty();
        }
        String name = action.trim();
        if (platformContracts.actions().contains(name)) {
            return Optional.of(platformContract(name));
        }
        return Optional.empty();
    }

    /** 按动作名查一条目录条目（含来源）。终端动作要设备 Schema，由 {@link #entryOf} 提供。 */
    public Optional<ContractEntry> platformEntry(String action) {
        return contract(action).map(c -> new ContractEntry(c, ContractSource.PLATFORM));
    }

    /** 在给定设备 Schema 上按动作名查目录条目（含来源）。 */
    public Optional<ContractEntry> entryOf(DeviceCapabilities schema, String action) {
        if (action == null) {
            return Optional.empty();
        }
        String name = action.trim();
        Optional<ContractEntry> platform = platformEntry(name);
        if (platform.isPresent()) {
            return platform;
        }
        if ((schema == null ? CapabilityPackaging.BUSINESS_ACTIONS : CapabilityPackaging.businessRecipes(schema)).contains(name)) {
            return Optional.of(packagedEntry(name));
        }
        if (schema != null && schema.action(name) != null) {
            return terminalEntries(schema).stream()
                    .filter(entry -> entry.action().equals(name))
                    .findFirst();
        }
        return Optional.empty();
    }

    /** 面向编辑器和调试台的动作说明；终端参数仍以设备 Schema 为唯一依据。 */
    public ActionDocumentation documentation(DeviceCapabilities schema, ContractEntry entry) {
        String action = entry.action();
        if ("audio.play".equals(action)) {
            return new ActionDocumentation("播放音频或把文本合成为语音后播放", List.of(
                    new ParameterDocumentation("source", "resource", false, null, null, null, null),
                    new ParameterDocumentation("tone", "text", false, null, null, null, List.of("short", "double", "low"))),
                    "platform_recipe", List.of("business"));
        }
        if ("audio.record".equals(action)) {
            return new ActionDocumentation("采集生成一个产物；填入文字时自动转写，播放时使用原声", List.of(
                    new ParameterDocumentation("mode", "text", false, null, null, null, List.of("toggle", "timed")),
                    new ParameterDocumentation("duration_ms", "int", false, 1, 30000, "ms", null)),
                    "platform_recipe", List.of("business"));
        }
        if ("image.show".equals(action)) {
            return new ActionDocumentation("缩放图片并转换为终端索引帧后显示", List.of(
                    new ParameterDocumentation("image", "image", true, null, null, null, null)),
                    "platform_recipe", List.of("business"));
        }
        if ("light.sequence".equals(action) || "display.canvas".equals(action)) {
            var parameters = new ArrayList<ParameterDocumentation>();
            parameters.add(new ParameterDocumentation("creationId", "string", true, null, null, null, null));
            if ("light.sequence".equals(action)) {
                parameters.add(new ParameterDocumentation("repeat", "int", false, 0, 65535, null, null));
                parameters.add(new ParameterDocumentation("brightness", "int", false, 0, 100, null, null));
            }
            return new ActionDocumentation("按固定作品版本" + ("light.sequence".equals(action) ? "播放灯效；0无限循环，回执不代表播放结束" : "展示Canvas；复用已保存绘图内容"), parameters,
                    "platform_recipe", List.of("business"));
        }
        if ("canvas.play".equals(action)) {
            return new ActionDocumentation("把图片帧序列转换为 Canvas 动画后播放", List.of(
                    new ParameterDocumentation("frames", "series", true, null, null, null, null),
                    new ParameterDocumentation("fps", "int", false, 1, 30, null, null)),
                    "platform_recipe", List.of("business"));
        }
        if ("ui.show".equals(action)) {
            return new ActionDocumentation("显示已配置的界面", List.of(),
                    "platform_recipe", List.of("business"));
        }
        DeviceCapabilities.Action spec = schema == null ? null : schema.action(action);
        if (entry.source() == ContractSource.TERMINAL && spec != null) {
            List<ParameterDocumentation> schemaParameters = spec.params() == null ? List.of() : spec.params().stream()
                    .map(param -> new ParameterDocumentation(param.name(), param.type(), param.required(),
                            param.min(), param.max(), null, param.values())).toList();
            List<ParameterDocumentation> declaredParameters = schemaParameters.isEmpty()
                    ? terminalContractParameters(action) : schemaParameters;
            return new ActionDocumentation(descriptionOf(action), declaredParameters,
                    schemaParameters.isEmpty() ? "terminal_contract" : "device_schema",
                    spec.usableIn() == null ? List.of() : spec.usableIn());
        }
        List<ParameterDocumentation> parameters = entry.contract().in().entrySet().stream()
                .map(input -> new ParameterDocumentation(input.getKey(), input.getValue().id(),
                        true, null, null, null, null)).toList();
        return new ActionDocumentation(descriptionOf(action), parameters, "platform_contract", null);
    }

    /** 终端 command Schema 不带参数约束；这里只投影接入契约中明确写出的字段。 */
    private List<ParameterDocumentation> terminalContractParameters(String action) {
        return switch (action) {
            case "business.interaction" -> List.of(parameter("token", "string", 1, 95, "bytes"));
            case "feedback.rgb.set" -> List.of(
                    parameter("r", "int", 0, 255, null), parameter("g", "int", 0, 255, null),
                    parameter("b", "int", 0, 255, null), parameter("brightness", "int", 0, 100, null),
                    parameter("mode", "enum", null, null, null,
                            List.of("solid", "blink", "breathe", "rainbow", "chase"), false));
            case "system.volume.set", "system.brightness.set" ->
                    List.of(parameter("value", "int", 0, 100, null));
            case "business.trigger" -> List.of(parameter("token", "string", null, null, null));
            case "device.schema.get" -> List.of(parameter("kind", "enum", null, null, null,
                    List.of("command", "ui")));
            case "device.schemas.ready" -> List.of(
                    parameter("command_hash", "string", null, null, null),
                    parameter("ui_hash", "string", null, null, null));
            case "display.image.begin" -> List.of(
                    parameter("format", "enum", null, null, null, List.of("png", "jpeg")),
                    parameter("size", "int", 1, 1048576, null),
                    parameter("width", "int", 1, 512, null), parameter("height", "int", 1, 512, null),
                    parameter("transfer_id", "string", null, null, null),
                    parameter("scene_id", "string", null, null, null, false));
            case "display.theme.set" -> List.of(
                    parameter("background", "int", 0, 16777215, null), parameter("primary", "int", 0, 16777215, null),
                    parameter("muted", "int", 0, 16777215, null), parameter("accent", "int", 0, 16777215, null));
            case "display.lua.select" -> List.of(parameter("sha256", "string", null, null, null));
            case "display.canvas.open" -> List.of(
                    parameter("scene_id", "string", null, null, null, false),
                    parameter("width", "int", 16, 128, null, List.of(16, 32, 64, 128)),
                    parameter("height", "int", 16, 128, null, List.of(16, 32, 64, 128)),
                    parameter("bits_per_index", "int", null, null, null, List.of(1, 2, 4)),
                    parameter("palette", "array", null, null, null));
            case "audio.playback.start" -> List.of(
                    parameter("format", "enum", null, null, null, List.of("pcm_s16le")),
                    parameter("sample_rate", "int", 22050, 22050, null),
                    parameter("channels", "int", 1, 1, null));
            case "audio.playback.stop" -> List.of(parameter("immediate", "boolean", null, null, null, false));
            case "storage.status.get", "display.resource.status",
                    "audio.resource.stop", "audio.resource.status" -> List.of();
            case "storage.format" -> List.of(parameter("confirm", "enum", null, null, null,
                    List.of("erase_all"), true));
            case "resource.inventory.get" -> List.of(
                    parameter("generation", "int", 0, null, null, false),
                    parameter("start", "int", 0, 127, null, false),
                    parameter("limit", "int", 1, 8, null, false));
            case "resource.transfer.begin" -> List.of(
                    parameter("sha256", "string", 64, 64, "bytes", true),
                    parameter("type", "enum", null, null, null,
                            List.of("png", "jpeg", "lua_ui", "pcm_s16le"), true),
                    parameter("size", "int", 64, 8388608, "bytes", true),
                    parameter("transfer_id", "string", 32, 32, "bytes", true));
            case "resource.transfer.progress", "resource.transfer.commit", "resource.transfer.abort",
                    "resource.remove", "audio.resource.play" -> List.of(
                    parameter("sha256", "string", 64, 64, "bytes", true));
            case "display.resource.show" -> List.of(
                    parameter("sha256", "string", 64, 64, "bytes", true),
                    parameter("scene_id", "string", null, null, null, false));
            default -> List.of();
        };
    }

    private ParameterDocumentation parameter(String name, String type, Integer min, Integer max, String unit) {
        return parameter(name, type, min, max, unit, null, null);
    }

    private ParameterDocumentation parameter(String name, String type, Integer min, Integer max,
                                          String unit, List<?> values) {
        return parameter(name, type, min, max, unit, values, null);
    }

    private ParameterDocumentation parameter(String name, String type, Integer min, Integer max,
                                          String unit, Boolean required) {
        return parameter(name, type, min, max, unit, null, required);
    }

    private ParameterDocumentation parameter(String name, String type, Integer min, Integer max,
                                          String unit, List<?> values, Boolean required) {
        return new ParameterDocumentation(name, type, required, min, max, unit, values);
    }

    private String descriptionOf(String action) {
        if (PlatformActionContracts.AI_STT.equals(action)) return "将音频输入转写为文本";
        if (PlatformActionContracts.AI_TTS.equals(action)) return "将文本输入合成为音频";
        return switch (action) {
            case "audio.capture.start" -> "开始录音";
            case "audio.capture.stop" -> "停止录音";
            case "audio.capture.toggle" -> "切换录音状态";
            case "feedback.rgb.set" -> "设置 RGB 指示灯颜色与亮度";
            case "feedback.rgb.off" -> "关闭 RGB 指示灯";
            case "business.interaction" -> "向平台报告交互令牌";
            case "display.section.set" -> "设置屏幕分区内容";
            case "display.image.begin" -> "开始接收图像显示数据";
            case "display.image.end" -> "结束图像显示数据接收";
            case "display.canvas.open" -> "打开画布显示";
            case "display.canvas.close" -> "关闭画布显示";
            case "audio.playback.start" -> "开始播放音频";
            case "audio.playback.stop" -> "停止音频播放";
            case "system.volume.set" -> "设置设备音量";
            case "system.brightness.set" -> "设置设备亮度";
            case "system.reboot" -> "重启设备";
            case "system.provisioning.start" -> "启动设备配网";
            case "device.schema.get" -> "请求设备能力 Schema";
            case "device.schemas.ready" -> "通知设备能力 Schema 已就绪";
            case "business.scenes.replace" -> "替换设备规则投影";
            case "business.reset" -> "清除设备业务配置";
            case "business.trigger" -> "触发设备业务流程";
            case "storage.status.get" -> "查询 SD 卡存储状态";
            case "storage.format" -> "格式化 SD 卡（清空整张卡）";
            case "resource.inventory.get" -> "查询 SD 卡资源清单";
            case "resource.transfer.begin" -> "开始或恢复 SD 资源传输";
            case "resource.transfer.progress" -> "查询 SD 资源传输进度并校验完整资源";
            case "resource.transfer.commit" -> "校验并发布 SD 资源";
            case "resource.transfer.abort" -> "清理 SD 未完成传输";
            case "resource.remove" -> "删除 SD 完整资源";
            case "display.resource.show" -> "显示 SD 图片资源";
            case "display.resource.status" -> "查询当前 SD 图片显示状态";
            case "audio.resource.play" -> "播放 SD 音频资源";
            case "audio.resource.stop" -> "停止 SD 音频播放";
            case "audio.resource.status" -> "查询 SD 音频播放状态";
            default -> "设备声明的动作：" + action;
        };
    }

    private ContractEntry packagedEntry(String name) {
        Map<String, ValueType> inputs = switch (name) {
            case "audio.play" -> Map.of("source", ValueType.PRODUCT, "tone", ValueType.TEXT);
            case "audio.record" -> Map.of("duration_ms", ValueType.NUMBER, "mode", ValueType.TEXT);
            case "image.show" -> Map.of("image", ValueType.IMAGE);
            case "canvas.play" -> Map.of("frames", ValueType.SERIES, "fps", ValueType.NUMBER);
            case "light.sequence" -> Map.of("creationId", ValueType.TEXT, "repeat", ValueType.NUMBER, "brightness", ValueType.NUMBER);
            case "display.canvas" -> Map.of("creationId", ValueType.TEXT);
            default -> Map.of();
        };
        Map<String, ValueType> outputs = "audio.record".equals(name)
                ? Map.of("result", ValueType.PRODUCT) : Map.of();
        return new ContractEntry(new ActionContract(name, ActionContract.ROLE_EXECUTOR, "1",
                inputs, outputs, null, List.of(), false), ContractSource.PLATFORM);
    }

    /** 平台内置动作的完整契约（含 role/version/timeout/errors/idempotent）。 */
    private ActionContract platformContract(String action) {
        Map<String, ValueType> in = parametersOf(action);
        Map<String, ValueType> out = outputsOf(action);
        return new ActionContract(action, ActionContract.ROLE_CONVERTER, "1",
                in, out, null,
                errorsOf(action), true);
    }

    // ── ActionContractSource（校验器只问这两件事）──

    @Override
    public Optional<ValueType> parameter(String action, String parameter) {
        if ("audio.play".equals(action)) {
            if ("source".equals(parameter)) return Optional.of(ValueType.PRODUCT);
            if ("audio".equals(parameter)) return Optional.of(ValueType.AUDIO);
            if ("text".equals(parameter) || "tone".equals(parameter)) return Optional.of(ValueType.TEXT);
        }
        if ("audio.record".equals(action) && "duration_ms".equals(parameter)) {
            return Optional.of(ValueType.NUMBER);
        }
        if ("audio.record".equals(action) && "mode".equals(parameter)) return Optional.of(ValueType.TEXT);
        if ("image.show".equals(action) && "image".equals(parameter)) return Optional.of(ValueType.IMAGE);
        if ("canvas.play".equals(action)) {
            if ("frames".equals(parameter)) return Optional.of(ValueType.SERIES);
            if ("fps".equals(parameter)) return Optional.of(ValueType.NUMBER);
        }
        if ("light.sequence".equals(action) || "display.canvas".equals(action))
            return Optional.ofNullable(packagedEntry(action).contract().in().get(parameter));
        return platformContracts.parameter(action, parameter);
    }

    @Override
    public Optional<ValueType> output(String action, String slot) {
        if ("audio.record".equals(action) && "result".equals(slot)) return Optional.of(ValueType.PRODUCT);
        return platformContracts.output(action, slot);
    }

    // ── 内部：从 PlatformActionContracts 派生完整契约 ────────────────────────

    private Map<String, ValueType> parametersOf(String action) {
        Map<String, ValueType> table = new LinkedHashMap<>();
        for (String name : declaredParameters(action)) {
            platformContracts.parameter(action, name).ifPresent(type -> table.put(name, type));
        }
        return Collections.unmodifiableMap(table);
    }

    private Map<String, ValueType> outputsOf(String action) {
        Map<String, ValueType> table = new LinkedHashMap<>();
        for (String name : declaredOutputs(action)) {
            platformContracts.output(action, name).ifPresent(type -> table.put(name, type));
        }
        return Collections.unmodifiableMap(table);
    }

    private List<String> errorsOf(String action) {
        // 平台内置转换当前只有一类失败：provider 不可用 / 未产出。机器可读错误码供调用层映射。
        return switch (action) {
            case PlatformActionContracts.AI_STT, PlatformActionContracts.AI_TTS ->
                    List.of("provider_unavailable", "empty_result");
            default -> List.of();
        };
    }

    /** 平台内置动作的入参名清单（从契约表派生，避免散落字面量）。 */
    private Set<String> declaredParameters(String action) {
        return switch (action) {
            case PlatformActionContracts.AI_STT -> Set.of("audio");
            case PlatformActionContracts.AI_TTS -> Set.of("text");
            default -> Set.of();
        };
    }

    private Set<String> declaredOutputs(String action) {
        return switch (action) {
            case PlatformActionContracts.AI_STT -> Set.of("text");
            case PlatformActionContracts.AI_TTS -> Set.of("audio");
            default -> Set.of();
        };
    }

    /** 全部平台内置动作名（供调试面列出"平台能做什么"）。 */
    public Set<String> platformActionNames() {
        return new LinkedHashSet<>(platformContracts.actions());
    }
}
