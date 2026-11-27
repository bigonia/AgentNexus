package com.zwbd.agentnexus.sdui.v2.capability;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory;
import com.zwbd.agentnexus.sdui.capability.contract.CapabilityDeviceDirectory.DeviceSummary;
import com.zwbd.agentnexus.sdui.v2.session.DeviceConnectionRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 能力查询的唯一出口。
 *
 * <p>管理面（能力域、板型域、调试域、工作流编辑器的节点目录）全部经本类读取设备能力，
 * 不再存在第二份能力快照。旧实现有两条并行的能力来源：设备上报的"能力名称列表"
 * （{@code CapabilitySchema.CapabilitySnapshot}）与静态能力目录（{@code CapabilityCatalog}）。
 * v2 只有一个来源——设备通过 {@code capability_hash} + 完整 Schema 声明的机器可校验能力
 * （04_PROTOCOL_MODEL.md §4）。因此本类的所有视图都由 {@link CapabilitySchemaV2} 推导，
 * 不引入任何平台侧的能力推断。</p>
 *
 * <p>在线态只认 v2 连接注册表，不能由设备表的历史状态推断。</p>
 *
 * <p>租户边界：{@code sdui_device} 是全局表（以 {@code user_id} 列区分归属），因此按租户过滤
 * 在本类内完成，而不是依赖 Hibernate 的自动过滤。</p>
 */
@Service
@RequiredArgsConstructor
public class CapabilityQueryService {

    /** "未归类"桶的展示名。终端 Schema 若不声明 {@code board}，其设备归入此桶而不是被丢弃。 */
    public static final String UNCLASSIFIED_LABEL = "未归类（Schema 未声明 board）";

    public record BoardDeviceSelection(boolean boardFound, Optional<String> representativeDevice,
                                       boolean online) {
        public BoardDeviceSelection {
            representativeDevice = representativeDevice == null ? Optional.empty() : representativeDevice;
        }
    }

    public record SyncStatus(String deviceId, boolean online, String state, String protocolVersion,
                             String commandSchemaHash, String uiSchemaHash,
                             boolean commandSchemaCached, boolean uiSchemaCached,
                             String missingKind, String failure, boolean businessAllowed) {}

    public record CapabilitySummary(String deviceId, boolean online, String syncState,
                                    String commandSchemaHash, String uiSchemaHash, boolean schemaSynced,
                                    String board, String protocolVersion, String schemaVersion,
                                    int actionCount, int triggerCount, CapabilitySchemaV2.Surface surface) {}

    public record BoardSummary(String board, String label, int deviceCount, int onlineCount, int syncedCount,
                               List<String> exampleDeviceIds, int actionCount, int triggerCount,
                               String protocolVersion, String schemaVersion) {}

    public record CapabilityOverview(int deviceCount, long onlineCount, long syncedCount,
                                     int cachedSchemaCount, List<BoardSummary> boards) {
        public CapabilityOverview {
            boards = List.copyOf(boards);
        }
    }

    private final CapabilityRegistryV2 capabilities;
    private final DeviceConnectionRegistry connections;
    private final CapabilityDeviceDirectory devices;

    // ── 设备与在线态 ────────────────────────────────────────────────────────

    /** 当前租户可见的设备。 */
    public List<DeviceSummary> visibleDevices() {
        return devices.findOwnedBy(GlobalContext.getUserId());
    }

    /** 当前租户可见的指定设备。 */
    public Optional<DeviceSummary> device(String deviceId) {
        return devices.findOwned(GlobalContext.getUserId(), deviceId);
    }

    /** 在线态的唯一判据。 */
    public boolean online(String deviceId) {
        return connections.isOnline(deviceId);
    }

    /** 设备当前生效的能力 Schema；未完成同步时为空。 */
    public Optional<CapabilitySchemaV2> schemaOf(String deviceId) {
        return capabilities.schemaFor(deviceId);
    }

    /**
     * 设备**声明过**的能力 Schema：当前协商态优先，取不到时回落到留存的关联（增量 1）。
     *
     * <p>只给**编辑期**用：编译、诊断、动作清单要能在设备离线时照常工作（业务模型 §10
     * "能力快照要留存，否则设备离线时无法配置、也无法预检"）。
     * **下发门禁不得用它**——那要用 {@link #schemaOf}，否则会拿一份旧快照放行下发。</p>
     */
    public Optional<CapabilitySchemaV2> knownSchemaOf(String deviceId) {
        return capabilities.knownSchemaFor(deviceId);
    }

    /**
     * 设备板型。
     *
     * <p>v2 的终端命令 Schema 目前**不含** {@code board}（它描述能力，不描述机型），设备表也没有
     * 板型列，因此本方法在终端补上该字段之前只能返回空——这类设备在 {@link #boards()} 里归入
     * "未归类"，而不是被静默丢弃。缺口已登记在《交付台账》§6.13。</p>
     */
    public Optional<String> boardOf(String deviceId) {
        return schemaOf(deviceId).map(CapabilitySchemaV2::board)
                .filter(board -> board != null && !board.isBlank());
    }

    /**
     * 设备允许的 Section 类型（{@code surface.ui.sectionTypes}）。
     *
     * <p>UI 模板的可用性门禁读这里——设备声明它接受哪些 Section 类型，平台据此判断
     * 某个模板能否下发给它。v2 已裁决 Section 类型的能力门禁归 {@code CapabilitySchemaV2}
     * 承担（{@code v2.display.SectionViewResolver} 明确不在渲染侧二次判断），因此这是
     * 该问题的唯一来源，不再并读旧的 {@code CapabilitySnapshot}。</p>
     *
     * <p>未完成能力同步的设备返回空集——调用方据此拒绝下发，而不是回退到旧能力快照。</p>
     */
    public Set<String> sectionTypes(String deviceId) {
        CapabilitySchemaV2 schema = schemaOf(deviceId).orElse(null);
        if (schema == null || schema.surface() == null || schema.surface().ui() == null
                || schema.surface().ui().sectionTypes() == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(schema.surface().ui().sectionTypes());
    }

    // ── 能力域视图 ─────────────────────────────────────────────────────────

    /**
     * 能力摘要：回答"这台设备现在能做什么、同步到哪一步"。
     * 不返回完整 Schema——那由 {@code /schema} 单独承担，避免详情接口随 Schema 体积膨胀。
     */
    public CapabilitySummary summary(String deviceId) {
        CapabilitySchemaV2 schema = schemaOf(deviceId).orElse(null);
        return new CapabilitySummary(deviceId, online(deviceId), capabilities.readinessOf(deviceId).name(),
                capabilities.declaredHashOf(deviceId, SchemaKind.COMMAND).orElse(null),
                capabilities.declaredHashOf(deviceId, SchemaKind.UI).orElse(null), schema != null,
                schema == null ? null : schema.board(), schema == null ? null : schema.protocolVersion(),
                schema == null ? null : schema.schemaVersion(),
                schema == null || schema.actions() == null ? 0 : schema.actions().size(),
                schema == null || schema.triggers() == null ? 0 : schema.triggers().size(),
                schema == null ? null : schema.surface());
    }

    /** 动作目录。{@code usableIn} 决定该动作能否出现在本地响应序列、能否被平台请求。 */
    public List<CapabilitySchemaV2.ActionSpec> actions(String deviceId) {
        CapabilitySchemaV2 schema = schemaOf(deviceId).orElse(null);
        if (schema == null || schema.actions() == null) {
            return List.of();
        }
        return List.copyOf(schema.actions());
    }

    /** 可配置触发源目录。"可配置"是能否出现在工作流绑定表里的判据。 */
    public List<CapabilitySchemaV2.TriggerSpec> triggers(String deviceId) {
        CapabilitySchemaV2 schema = schemaOf(deviceId).orElse(null);
        if (schema == null || schema.triggers() == null) {
            return List.of();
        }
        return List.copyOf(schema.triggers());
    }

    /**
     * 能力协商进度：定位"为什么这台设备还不能接业务"。
     *
     * <p>{@code state} 的五个取值对应协商链路上的五个位置；只有 {@code READY}
     * （终端主动上报过 {@code device.ready}）才允许下发业务。</p>
     *
     * <p>字段名恒为 {@code state}：{@code DeviceController}（设备列表的
     * {@code capabilitySyncState}）按这个名字取值；改名必须同步更新对应的管理面投影。</p>
     */
    public SyncStatus sync(String deviceId) {
        CapabilityRegistryV2.Readiness readiness = capabilities.readinessOf(deviceId);
        String commandHash = capabilities.declaredHashOf(deviceId, SchemaKind.COMMAND).orElse(null);
        String uiHash = capabilities.declaredHashOf(deviceId, SchemaKind.UI).orElse(null);
        return new SyncStatus(deviceId, online(deviceId), readiness.name(),
                capabilities.protocolVersionOf(deviceId).orElse(null), commandHash, uiHash,
                commandHash != null && capabilities.isKnown(SchemaKind.COMMAND, commandHash),
                uiHash != null && capabilities.isKnown(SchemaKind.UI, uiHash),
                capabilities.missingKind(deviceId).map(SchemaKind::wireName).orElse(null),
                capabilities.failureOf(deviceId).orElse(null), readiness.allowsBusiness());
    }

    /** 全平台能力概览。 */
    public CapabilityOverview overview() {
        List<DeviceSummary> devices = visibleDevices();
        long synced = devices.stream()
                .filter(d -> capabilities.readinessOf(d.deviceId()) == CapabilityRegistryV2.Readiness.READY)
                .count();
        return new CapabilityOverview(devices.size(),
                devices.stream().filter(d -> online(d.deviceId())).count(), synced,
                capabilities.cachedSchemaCount(), boards());
    }

    // ── 板型域视图 ─────────────────────────────────────────────────────────

    /**
     * 板型聚合。板型以设备记录为准（终端 Schema 不描述机型），能力计数来自设备当前 Schema。
     * 没有板型信息的设备单独归入"未归类"，避免"设备明明在但板型列表里没有它"这类静默丢失。
     *
     * <p>"未归类"桶按与其他板型**同一套聚合逻辑**统计，只是 {@code board} 为空、{@code label}
     * 换成说明文字。曾经它只记设备总数、把在线数与已同步数硬写成 0 —— 于是"设备在线但板型未归类"
     * 在管理面上显示为全离线，比丢失更糟：它给出的是错误结论。</p>
     */
    public List<BoardSummary> boards() {
        Map<String, BoardAggregate> aggregates = new LinkedHashMap<>();
        BoardAggregate unclassified = null;
        for (DeviceSummary device : visibleDevices()) {
            String deviceId = device.deviceId();
            String board = boardOf(deviceId).orElse(null);
            CapabilitySchemaV2 schema = schemaOf(deviceId).orElse(null);
            boolean online = online(deviceId);
            boolean synced = capabilities.readinessOf(deviceId) == CapabilityRegistryV2.Readiness.READY;

            if (board == null) {
                if (unclassified == null) {
                    unclassified = new BoardAggregate(null, schema, UNCLASSIFIED_LABEL);
                }
                unclassified.add(device, online, synced);
                unclassified.observe(schema);
                continue;
            }
            BoardAggregate aggregate = aggregates.computeIfAbsent(board,
                    key -> new BoardAggregate(key, schema, key));
            aggregate.add(device, online, synced);
            aggregate.observe(schema);
        }

        List<BoardSummary> result = new ArrayList<>();
        for (BoardAggregate aggregate : aggregates.values()) {
            result.add(aggregate.toSummary());
        }
        result.sort(Comparator.comparing(BoardSummary::board));
        if (unclassified != null) {
            result.add(unclassified.toSummary());
        }
        return result;
    }

    /** 板型详情；板型不存在时为空。不匹配"未归类"桶——那是"没有板型"而不是"一个叫未归类的板型"。 */
    public Optional<BoardSummary> board(String board) {
        return boards().stream()
                .filter(item -> board != null && board.equals(item.board()))
                .findFirst();
    }

    /**
     * 板型的一个代表设备：优先在线，其次任意一台。
     *
     * <p>{@code board} 为 {@code null} 表示**不限板型**（"未归类"桶也在此列）：调用方问的是
     * "随便给我一台能代表该板型/该租户的设备"。早期实现把 null 当成"没有板型能满足"，
     * 结果是不传板型时恒返回空，而调用方只会看到"没有设备"。</p>
     */
    public Optional<String> representativeDevice(String board) {
        List<String> candidates = new ArrayList<>();
        for (DeviceSummary device : visibleDevices()) {
            String deviceId = device.deviceId();
            if (board == null || board.equals(boardOf(deviceId).orElse(null))) {
                candidates.add(deviceId);
            }
        }
        return candidates.stream().filter(this::online).findFirst()
                .or(() -> candidates.stream().findFirst());
    }

    /** Resolves board existence and its representative device once for board-level catalog queries. */
    public BoardDeviceSelection boardDeviceSelection(String board) {
        if (board(board).isEmpty()) {
            return new BoardDeviceSelection(false, Optional.empty(), false);
        }
        Optional<String> representative = representativeDevice(board);
        if (representative.isEmpty()) {
            return new BoardDeviceSelection(true, Optional.empty(), false);
        }
        return new BoardDeviceSelection(true, representative, online(representative.get()));
    }

    // ── 内部 ───────────────────────────────────────────────────────────────

    /** 一个板型的设备聚合。 */
    private static final class BoardAggregate {

        private final String board;
        private final String label;
        private CapabilitySchemaV2 reference;
        private final Set<String> exampleDeviceIds = new LinkedHashSet<>();
        private int deviceCount;
        private int onlineCount;
        private int syncedCount;

        private BoardAggregate(String board, CapabilitySchemaV2 reference, String label) {
            this.board = board;
            this.label = label;
            this.reference = reference;
        }

        /** 用任一已就绪设备的 Schema 作为该板型的能力样本；未同步的设备不参与。 */
        private void observe(CapabilitySchemaV2 schema) {
            if (schema != null && reference == null) {
                reference = schema;
            }
        }

        private void add(DeviceSummary device, boolean online, boolean synced) {
            deviceCount++;
            if (online) {
                onlineCount++;
            }
            if (synced) {
                syncedCount++;
            }
            if (exampleDeviceIds.size() < 5) {
                exampleDeviceIds.add(device.deviceId());
            }
        }

        private BoardSummary toSummary() {
            return new BoardSummary(board, label, deviceCount, onlineCount, syncedCount,
                    List.copyOf(exampleDeviceIds),
                    reference == null || reference.actions() == null ? 0 : reference.actions().size(),
                    reference == null || reference.triggers() == null ? 0 : reference.triggers().size(),
                    reference == null ? null : reference.protocolVersion(),
                    reference == null ? null : reference.schemaVersion());
        }
    }
}
