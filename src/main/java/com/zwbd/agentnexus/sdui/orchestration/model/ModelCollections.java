package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 模型内部使用的集合拷贝工具。
 *
 * <p>为什么不用 {@code Map.copyOf}：它**拒绝 null 值**，而本模型里有两处"合法地为 null"：</p>
 * <ul>
 *   <li>外部触发器的契约名写错时 {@link ValueType#fromId} 返回 {@code null}——这个 null **必须保留**，
 *       否则"类型名打错"会在解码阶段就变成"这一项不见了"，M4 再也报不出是哪一格写错了；</li>
 *   <li>步骤参数的字面量可以是 {@code null}（JSON 里的 {@code null} 是一个正常取值）。</li>
 * </ul>
 *
 * <p>同时仍然要**不可变**：模型是值对象，共享出去之后不能被调用方偷偷改。</p>
 */
final class ModelCollections {

    private ModelCollections() {
    }

    /** 不可变拷贝，容忍 null 值；入参为 null 时返回空 Map。 */
    static <K, V> Map<K, V> immutable(Map<K, V> source) {
        if (source == null || source.isEmpty()) {
            return Map.of();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<>(source));
    }

    /** 可变拷贝，供 `withXxx` 这类改写方法构造新值时使用。 */
    static <K, V> Map<K, V> mutable(Map<K, V> source) {
        return source == null ? new LinkedHashMap<>() : new LinkedHashMap<>(source);
    }

    /** 不可变拷贝，容忍 null 元素。 */
    static <T> List<T> immutable(List<T> source) {
        if (source == null || source.isEmpty()) {
            return List.of();
        }
        return Collections.unmodifiableList(new java.util.ArrayList<>(source));
    }
}
