package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;
import org.springframework.stereotype.Component;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 平台自带动作的值契约登记表（M7 的种子）。
 *
 * <h2>为什么现在只有两条，而且它们不是编造的</h2>
 * <p>业务模型 §5.5 只定义了两种转换，且逐字给出了它们的入参与产出：</p>
 * <pre>
 * { "action": "ai.stt", "with": { "audio": "@capture.audio" }, "produces": { "text": "@capture.text" } }
 * { "action": "ai.tts", "with": { "text":  "@peer.say.value" }, "produces": { "audio": "@say.audio" } }
 * </pre>
 * <p>这就是本表当前的全部内容。**不往里加"看起来应该有"的动作**：一张凭印象补出来的契约表会让
 * 校验器报出用户无法理解的错误，而且 M7 落地时无从判断哪几条是真的。</p>
 *
 * <h2>终端动作为什么不在本表里</h2>
 * <p>终端 Schema 只声明动作名清单，不含参数约束（这一点由 {@code TerminalSchemaProjection} 明确写下），
 * 所以"终端动作的参数类型"在 M7 之前**不存在真值**。此处返回空即"不知道"，
 * {@code BusinessConfigChecker} 据此跳过类型判定——宁可不报，也不假报。</p>
 *
 * <h2>为什么不直接实现 {@link ActionContractSource}</h2>
 * <p>M7 落地后，能力目录的权威出口是 {@code orchestration.catalog.ActionCatalogService}
 * （终端 Schema 投影 + 本表）。
 * 本表退化为**数据源**，不再作为 {@code ActionContractSource} 的 bean 暴露——否则 Spring 会看到
 * 两个 {@code ActionContractSource} 实现（本表 + 目录服务）而注入失败。{@code parameter}/{@code output}
 * 两个方法保留为普通方法（去掉 {@code @Override}），由 {@code ActionCatalogService} 委托调用。</p>
 */
@Component
public class PlatformActionContracts {

    /** 音频 → 文本。 */
    public static final String AI_STT = "ai.stt";

    /** 文本 → 音频。 */
    public static final String AI_TTS = "ai.tts";

    private static final Map<String, Map<String, ValueType>> PARAMETERS = parameters();
    private static final Map<String, Map<String, ValueType>> OUTPUTS = outputs();

    /** 某个动作的某个入参期望的值种类；未声明时为空。 */
    public Optional<ValueType> parameter(String action, String parameter) {
        if (action == null || parameter == null) {
            return Optional.empty();
        }
        Map<String, ValueType> declared = PARAMETERS.get(action.trim());
        return declared == null ? Optional.empty() : Optional.ofNullable(declared.get(parameter.trim()));
    }

    /** 某个动作的某个产出槽的值种类；未声明时为空。 */
    public Optional<ValueType> output(String action, String slot) {
        if (action == null || slot == null) {
            return Optional.empty();
        }
        Map<String, ValueType> declared = OUTPUTS.get(action.trim());
        return declared == null ? Optional.empty() : Optional.ofNullable(declared.get(slot.trim()));
    }

    /** 全部已登记的动作名——编辑器"一键插入转换"要按它列出可用转换。 */
    public java.util.Set<String> actions() {
        return Collections.unmodifiableSet(PARAMETERS.keySet());
    }

    /**
     * 给定"实际类型 → 期望类型"，返回应当插入的转换动作；没有可用转换时为空。
     *
     * <p>与 {@link ValueType#convertible} 同源：只有 {@code text ↔ audio} 一对，R13 明确其余一律报错。</p>
     */
    public Optional<String> converterFor(ValueType actual, ValueType expected) {
        if (actual == null || expected == null || actual == expected || !ValueType.convertible(actual, expected)) {
            return Optional.empty();
        }
        return Optional.of(actual == ValueType.AUDIO ? AI_STT : AI_TTS);
    }

    private static Map<String, Map<String, ValueType>> parameters() {
        Map<String, Map<String, ValueType>> table = new LinkedHashMap<>();
        table.put(AI_STT, declared(Map.of("audio", ValueType.AUDIO)));
        table.put(AI_TTS, declared(Map.of("text", ValueType.TEXT)));
        return Collections.unmodifiableMap(table);
    }

    private static Map<String, Map<String, ValueType>> outputs() {
        Map<String, Map<String, ValueType>> table = new LinkedHashMap<>();
        table.put(AI_STT, declared(Map.of("text", ValueType.TEXT)));
        table.put(AI_TTS, declared(Map.of("audio", ValueType.AUDIO)));
        return Collections.unmodifiableMap(table);
    }

    private static Map<String, ValueType> declared(Map<String, ValueType> entries) {
        return Collections.unmodifiableMap(new LinkedHashMap<>(entries));
    }
}
