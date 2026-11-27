package com.zwbd.agentnexus.sdui.orchestration.model;

import com.zwbd.agentnexus.sdui.orchestration.json.JsonValues;

/**
 * 步骤参数的一个实参：字面量、本次运行的 {@code @引用}，或固定素材库输入。
 *
 * <p>为什么要把它显式分出来，而不是让参数保持裸 {@code Object}：M4 要做**契约校验**
 * （"这个位置要 audio，你给的是 text"），M5/M6 要做**取值**（引用去本次交互的作用域里取，
 * 字面量原样用）。两者都必须先回答"这一格到底是引用还是字面量"。旧实现把这个问题留到运行时
 * 旧式运行时猜测会把引用错误变成难定位的执行异常；当前模型将引用与字面量显式区分，
 * 并在配置期完成引用校验。</p>
 */
public sealed interface ValueArgument {

    /** Fixed library input; frozen content is filled by the platform at deployment time. */
    record Catalog(String resourceId, String field, java.util.Map<String, Object> frozen) implements ValueArgument {
        public Catalog {
            resourceId = resourceId == null ? "" : resourceId.trim();
            frozen = frozen == null ? java.util.Map.of() : JsonValues.immutableObject(frozen);
        }

        public boolean metadata() { return field != null; }

        public Object metadataValue() {
            if (!metadata() || !frozen.containsKey(field)) {
                throw new IllegalArgumentException("素材信息尚未冻结，请重新部署");
            }
            return frozen.get(field);
        }
    }

    /** 字面量：数字、字符串、布尔、对象、数组。 */
    record Literal(Object value) implements ValueArgument {
        public Literal {
            value = JsonValues.immutableValue(value);
        }

        public static Literal of(Object value) {
            return new Literal(value);
        }
    }

    /** 引用：{@code @name}。 */
    record Reference(ValueReference ref) implements ValueArgument {

        public static Reference of(ValueReference ref) {
            return new Reference(ref);
        }
    }

    /**
     * 由配置（JSON 反序列化后的裸值）判定是引用还是字面量。
     *
     * <p>判定只看前缀 {@code @}。嵌套在对象 / 数组**内部**的引用不在本期范围，
     * 会按字面量原样保留。</p>
     */
    static ValueArgument of(Object raw) {
        if (raw instanceof ValueArgument argument) {
            return argument;
        }
        if (raw instanceof java.util.Map<?, ?> map && "catalog".equals(map.get("source"))) {
            java.util.Map<String, Object> frozen = new java.util.LinkedHashMap<>();
            if (map.get("frozen") instanceof java.util.Map<?, ?> values) {
                values.forEach((key, value) -> frozen.put(String.valueOf(key), value));
            }
            return new Catalog(map.get("resourceId") instanceof String id ? id : "",
                    map.get("field") instanceof String field ? field : null, frozen);
        }
        if (raw instanceof String text) {
            ValueReference ref = ValueReference.parse(text);
            if (ref != null) {
                return new Reference(ref);
            }
        }
        return new Literal(raw);
    }

    /** 是否是本次运行的产物引用。素材库输入具有独立身份，不属于运行作用域。 */
    default boolean isReference() {
        return this instanceof Reference;
    }

    /**
     * 回写配置时的形态：引用写成 {@code @name}，字面量原样返回。
     *
     * <p>它保证模型与配置之间是**无损往返**的——落库、导出、编辑器读写都依赖这一点。</p>
     */
    default Object raw() {
        if (this instanceof Catalog catalog) {
            java.util.Map<String, Object> raw = new java.util.LinkedHashMap<>();
            raw.put("source", "catalog");
            raw.put("resourceId", catalog.resourceId());
            if (catalog.field() != null) raw.put("field", catalog.field());
            if (!catalog.frozen().isEmpty()) raw.put("frozen", catalog.frozen());
            return raw;
        }
        return this instanceof Reference reference ? reference.ref().wire() : ((Literal) this).value();
    }

    /** 取引用；不是引用时返回 {@code null}。 */
    default ValueReference reference() {
        return this instanceof Reference reference ? reference.ref() : null;
    }
}
