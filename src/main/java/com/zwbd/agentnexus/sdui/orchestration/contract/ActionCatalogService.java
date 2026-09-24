package com.zwbd.agentnexus.sdui.orchestration.contract;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import com.zwbd.agentnexus.sdui.orchestration.validate.ActionContractSource;
import com.zwbd.agentnexus.sdui.orchestration.validate.PlatformActionContracts;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilitySchemaV2;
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
 *       {@code CapabilitySchemaV2} 声明的动作清单。终端 Schema 只声明动作名 + 参数约束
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
public class ActionCatalogService implements ActionContractSource {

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
    public List<ContractEntry> catalogFor(CapabilitySchemaV2 schema) {
        List<ContractEntry> entries = new ArrayList<>();
        entries.addAll(platformEntries());
        entries.addAll(terminalEntries(schema));
        return entries;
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
    public List<ContractEntry> terminalEntries(CapabilitySchemaV2 schema) {
        if (schema == null || schema.actions() == null) {
            return List.of();
        }
        List<ContractEntry> entries = new ArrayList<>();
        for (CapabilitySchemaV2.ActionSpec action : schema.actions()) {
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
    public Optional<ContractEntry> entryOf(CapabilitySchemaV2 schema, String action) {
        if (action == null) {
            return Optional.empty();
        }
        String name = action.trim();
        Optional<ContractEntry> platform = platformEntry(name);
        if (platform.isPresent()) {
            return platform;
        }
        if (schema != null && schema.action(name) != null) {
            return terminalEntries(schema).stream()
                    .filter(entry -> entry.action().equals(name))
                    .findFirst();
        }
        return Optional.empty();
    }

    /** 面向编辑器和调试台的动作说明；终端参数仍以设备 Schema 为唯一依据。 */
    public Map<String, Object> documentation(CapabilitySchemaV2 schema, ContractEntry entry) {
        Map<String, Object> documentation = new LinkedHashMap<>();
        String action = entry.action();
        documentation.put("description", descriptionOf(action));
        CapabilitySchemaV2.ActionSpec spec = schema == null ? null : schema.action(action);
        if (entry.source() == ContractSource.TERMINAL && spec != null) {
            documentation.put("parameters", spec.params() == null ? List.of() : spec.params().stream()
                    .map(param -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("name", param.name());
                        item.put("type", param.type());
                        item.put("required", param.required());
                        item.put("min", param.min());
                        item.put("max", param.max());
                        item.put("values", param.values());
                        return item;
                    }).toList());
            documentation.put("usableIn", spec.usableIn() == null ? List.of() : spec.usableIn());
        } else {
            documentation.put("parameters", entry.contract().in().entrySet().stream()
                    .map(input -> Map.<String, Object>of("name", input.getKey(),
                            "type", input.getValue().id(), "required", true)).toList());
        }
        return documentation;
    }

    private String descriptionOf(String action) {
        if (PlatformActionContracts.AI_STT.equals(action)) return "将音频输入转写为文本";
        if (PlatformActionContracts.AI_TTS.equals(action)) return "将文本输入合成为音频";
        return switch (action) {
            case "audio.record.start" -> "开始录音";
            case "audio.record.stop" -> "停止录音";
            case "audio.record.toggle" -> "切换录音状态";
            case "feedback.rgb.set" -> "设置 RGB 指示灯颜色与亮度";
            case "feedback.rgb.off" -> "关闭 RGB 指示灯";
            case "platform.interaction.report" -> "向平台报告交互令牌";
            case "display.section.set" -> "设置屏幕分区内容";
            case "display.image.begin" -> "开始接收图像显示数据";
            case "display.image.end" -> "结束图像显示数据接收";
            case "display.canvas.open" -> "打开画布显示";
            case "display.canvas.close" -> "关闭画布显示";
            case "audio.start" -> "开始播放音频";
            case "audio.stop" -> "停止音频播放";
            case "system.volume.set" -> "设置设备音量";
            case "system.brightness.set" -> "设置设备亮度";
            case "system.reboot" -> "重启设备";
            case "system.provisioning.start" -> "启动设备配网";
            case "device.schema.get" -> "请求设备能力 Schema";
            case "device.schemas.ready" -> "通知设备能力 Schema 已就绪";
            case "business.scenes.replace" -> "替换设备业务场景";
            case "business.reset" -> "清除设备业务配置";
            case "business.trigger" -> "触发设备业务流程";
            default -> "设备声明的动作：" + action;
        };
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
        return platformContracts.parameter(action, parameter);
    }

    @Override
    public Optional<ValueType> output(String action, String slot) {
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
