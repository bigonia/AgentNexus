package com.zwbd.agentnexus.sdui.v2.business;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v3 Binding 中的一个有序 Step。
 *
 * <p>01_INTERACTION_MODEL.md §2：Response 序列"有限、有序、不可编程"，不支持条件表达式、
 * 分支循环、动态跳转、等待云端业务结果、动态调用外部接口。因此本结构刻意只保留动作名与参数，
 * 不提供任何控制流字段。</p>
 *
 * <p>wire 形态按 v3 命令模型：{@code {"do":"command|emit","name":<名称>,"body":{<参数>}}}。终端把名称写在
 * {@code name} 而不是 {@code action}，参数写在 {@code body} 而不是 {@code params}，平台侧字段名
 * 保持内部语义，只在 {@link #toWire()} 一次映射——下半段改名字段名是最容易漂移的地方，收敛在一个
 * 方法里比散在调用点可控。</p>
 *
 * @param action Command 名称或 {@code business.interaction} Event
 * @param params 参数表；缺省为空表
 */
public record ResponseStep(String action, Map<String, Object> params) {

    public static final String PAGE = "display.page.show";

    public static ResponseStep page(String id) { return of(PAGE, Map.of("page_id", id)); }

    /** 终端接入指南 §5.1：单条绑定允许的动作数下限。 */
    public static final int MIN_PER_BINDING = 1;

    /** 终端接入指南 §5.1：单条绑定允许的动作数上限。 */
    public static final int MAX_PER_BINDING = 4;

    public ResponseStep {
        var values = new LinkedHashMap<String,Object>(params == null ? Map.of() : params);
        if (action != null && action.startsWith("audio.capture.")) values.putIfAbsent("mode","stream");
        params = Map.copyOf(values);
    }

    public static ResponseStep of(String action) {
        return new ResponseStep(action, Map.of());
    }

    public static ResponseStep of(String action, Map<String, Object> params) {
        return new ResponseStep(action, params);
    }

    /** 替换参数表，用于在准备阶段注入平台生成的 token。 */
    public ResponseStep withParams(Map<String, Object> newParams) {
        return new ResponseStep(action, newParams);
    }

    /** v3 Binding Step: command execution or an interaction event. */
    public Map<String, Object> toWire() {
        Map<String, Object> wire = new LinkedHashMap<>();
        if (PAGE.equals(action)) return Map.of("do", "page", "name", params.get("page_id"));
        wire.put("do", "business.interaction".equals(action) ? "emit" : "command");
        wire.put("name", action);
        if (!params.isEmpty()) {
            wire.put("body", params);
        }
        return wire;
    }

    /**
     * 从持久化的 wire 形态还原。
     *
     * <p>两个方向都要有：部署记录里固化的就是 wire 形态，而"重启后把配置重新推回设备"必须能把它
     * 读回模型。只写 {@link #toWire()} 而不写这个方向，就会出现"库里存得下、重启后读不出来"——
     * 数据看着都在，业务却恢复不了。</p>
     *
     * <p>缺 {@code name} 时返回 {@code null} 而不是造一个占位动作名：动作名决定终端执行什么，
     * 猜一个等于伪造一条下行。</p>
     */
    @SuppressWarnings("unchecked")
    public static ResponseStep fromWire(Map<String, Object> wire) {
        if (wire == null) {
            return null;
        }
        Object name = wire.get("name");
        Object operation = wire.get("do");
        if ("page".equals(operation) && name instanceof String id && id.matches("[A-Za-z0-9_-]{1,64}")
                && !wire.containsKey("body")) return page(id);
        if (!(name instanceof String action) || action.isBlank()
                || !("business.interaction".equals(action) ? "emit".equals(operation)
                : "command".equals(operation))) {
            return null;
        }
        Object body = wire.get("body");
        return new ResponseStep(action, body instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of());
    }
}
