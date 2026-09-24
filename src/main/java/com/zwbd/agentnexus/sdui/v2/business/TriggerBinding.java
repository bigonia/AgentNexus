package com.zwbd.agentnexus.sdui.v2.business;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一条 Trigger → Response 序列的绑定。
 *
 * <p>01_INTERACTION_MODEL.md §3：云端 Trigger "由平台通过 Socket 请求触发，并携带平台预先配置的
 * 不透明 {@code token}"；token 本身就是云端 Trigger 的控制参数，不再增加额外开关、业务类型或
 * 动态动作参数。</p>
 *
 * <p><b>wire 上的 trigger 名</b>：终端接入指南 §5.1 把支持的 trigger 写成
 * {@code button.pwr.short_press} 与 {@code platform.trigger.<token>} 两种形态——触发源与 token
 * 都编码在同一个字符串里，**没有独立的 {@code source} / {@code token} 字段**。因此内部保留
 * {@code triggerId} + {@code source} + {@code token} 三件套（便于平台侧按逻辑 id 聚合与查表），
 * 在 {@link #toWire()} 时合成终端认识的单个名字。</p>
 *
 * @param triggerId  逻辑触发源。物理触发为具体事件名（{@code button.pwr.short_press}），
 *                   云端触发为来源前缀本身（{@code platform.trigger}），token 另存
 * @param source     Trigger 来源
 * @param token      仅 {@link TriggerSource#PLATFORM} 需要，平台生成
 * @param responses  有序响应序列
 * @param contextRef 平台侧上下文引用；终端不感知，{@code null} 表示无业务上下文
 */
public record TriggerBinding(String triggerId, TriggerSource source, String token,
                             List<ResponseStep> responses, String contextRef) {

    /** 终端接入指南 §5.1：{@code platform.interaction.report} 的 token 长度为 1～95 bytes。 */
    public static final int REPORT_TOKEN_MAX_BYTES = 95;

    public TriggerBinding {
        responses = responses == null ? List.of() : List.copyOf(responses);
    }

    /**
     * 不带平台上下文引用的绑定。
     *
     * <p>01§4 说平台"根据设备和 token 恢复业务上下文"。token 注册表里记录的
     * {@code contextRef} 就是恢复用的抓手：工作流部署时写入 {@code wf:<workflowId>:<triggerNodeId>}，
     * 交互上报回流后不必再去反查"哪次部署用了这个 triggerId"。不参与业务流程的绑定留空。</p>
     */
    public TriggerBinding(String triggerId, TriggerSource source, String token, List<ResponseStep> responses) {
        this(triggerId, source, token, responses, null);
    }

    public boolean isPlatformTrigger() {
        return source == TriggerSource.PLATFORM;
    }

    public boolean hasContext() {
        return contextRef != null && !contextRef.isBlank();
    }

    /**
     * 终端 wire 上的 trigger 名字。
     *
     * <pre>
     * 物理触发  button.pwr.short_press      （triggerId 即最终名字）
     * 云端触发  platform.trigger.&lt;token&gt;   （前缀 + token）
     * </pre>
     *
     * <p>云端触发缺 token 时退化为前缀本身，这只可能出现在准备阶段之前的草稿上；真正下发前
     * 一定会被 {@code BusinessConfigValidator} 拦下。</p>
     */
    public String wireTrigger() {
        if (isPlatformTrigger()) {
            return token == null || token.isBlank()
                    ? TriggerSource.PLATFORM.idPrefix()
                    : TriggerSource.PLATFORM.idPrefix() + "." + token;
        }
        return triggerId;
    }

    /**
     * 供终端使用的 wire 形式。
     *
     * <p>刻意不含 {@code contextRef}：它是平台内部用来恢复业务上下文的引用，终端只保存并回传 token，
     * 不感知也不应携带业务语义（01§4）。也不含 {@code source}：来源已由 trigger 名表达。</p>
     */
    public Map<String, Object> toWire() {
        Map<String, Object> wire = new LinkedHashMap<>();
        wire.put("trigger", wireTrigger());
        wire.put("responses", responses.stream().map(ResponseStep::toWire).toList());
        return wire;
    }

    /** 部署快照保留平台侧逻辑 id 与上下文，重启恢复时不从 wire 名猜测。 */
    public Map<String, Object> toPersisted() {
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("triggerId", triggerId);
        persisted.put("wireTrigger", wireTrigger());
        persisted.put("source", source == null ? null : source.wire());
        persisted.put("contextRef", contextRef);
        persisted.put("responses", responses.stream().map(ResponseStep::toWire).toList());
        return persisted;
    }

    public TriggerBinding withToken(String newToken) {
        return new TriggerBinding(triggerId, source, newToken, responses, contextRef);
    }

    public TriggerBinding withResponses(List<ResponseStep> newResponses) {
        return new TriggerBinding(triggerId, source, token, newResponses, contextRef);
    }

    /**
     * 从**部署记录**里固化的形态还原。
     *
     * <p>三件套（{@code triggerId} / {@code source} / {@code token}）在 wire 上被合成了一个
     * {@code trigger} 名字，所以还原时要反过来拆：{@code source} 由 {@link TriggerSource#infer}
     * 从名字推断，{@code token} 由 {@link TriggerSource#tokenOf} 从名字里取。二者用的是同一份前缀
     * 常量，不和这里各写一遍。</p>
     *
     * <p>{@code triggerId} 优先取持久化值；缺失时才退回 wire 名字（云端形态下那就是
     * {@code platform.trigger.<token>}，不是一个可用的逻辑 id，但比丢弃整条绑定诚实）。</p>
     */
    @SuppressWarnings("unchecked")
    public static TriggerBinding fromPersisted(Map<String, Object> persisted) {
        if (persisted == null) {
            return null;
        }
        Object rawWire = persisted.get("wireTrigger");
        String wire = rawWire instanceof String text && !text.isBlank() ? text : null;
        Object rawTriggerId = persisted.get("triggerId");
        String logicalId = rawTriggerId instanceof String text && !text.isBlank() ? text
                : (wire != null ? wire : null);
        if (logicalId == null) {
            return null;
        }
        Object rawSource = persisted.get("source");
        TriggerSource resolvedSource = rawSource instanceof String text ? TriggerSource.fromWire(text) : null;
        if (resolvedSource == null && wire != null) {
            resolvedSource = TriggerSource.infer(wire);
        }
        String resolvedToken = wire == null ? null : TriggerSource.tokenOf(wire);

        List<ResponseStep> steps = new ArrayList<>();
        if (persisted.get("responses") instanceof List<?> list) {
            for (Object item : list) {
                ResponseStep step = item instanceof Map<?, ?> raw
                        ? ResponseStep.fromWire((Map<String, Object>) raw) : null;
                if (step != null) {
                    steps.add(step);
                }
            }
        }
        Object rawContext = persisted.get("contextRef");
        return new TriggerBinding(logicalId, resolvedSource, resolvedToken, steps,
                rawContext instanceof String text && !text.isBlank() ? text : null);
    }
}
