package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 步骤参数的一个实参：要么是字面量，要么是一次 {@code @引用}。
 *
 * <p>为什么要把它显式分出来，而不是让参数保持裸 {@code Object}：M4 要做**契约校验**
 * （"这个位置要 audio，你给的是 text"），M5/M6 要做**取值**（引用去本次交互的作用域里取，
 * 字面量原样用）。两者都必须先回答"这一格到底是引用还是字面量"。旧实现把这个问题留到运行时
 * 用 {@code isRef} 猜，猜错了就静默返回空串（`NodeWorkflowParameterResolver`），
 * 于是"引用写错"表现为"用起来不对劲"而不是一条错误。</p>
 */
public sealed interface ValueArgument {

    /** 字面量：数字、字符串、布尔、对象、数组。 */
    record Literal(Object value) implements ValueArgument {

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
     * 会按字面量原样保留（与旧实现"只解析顶层引用"的边界一致）。</p>
     */
    static ValueArgument of(Object raw) {
        if (raw instanceof ValueArgument argument) {
            return argument;
        }
        if (raw instanceof String text) {
            ValueReference ref = ValueReference.parse(text);
            if (ref != null) {
                return new Reference(ref);
            }
        }
        return new Literal(raw);
    }

    /** 是否是引用。 */
    default boolean isReference() {
        return this instanceof Reference;
    }

    /**
     * 回写配置时的形态：引用写成 {@code @name}，字面量原样返回。
     *
     * <p>它保证模型与配置之间是**无损往返**的——落库、导出、编辑器读写都依赖这一点。</p>
     */
    default Object raw() {
        return this instanceof Reference reference ? reference.ref().wire() : ((Literal) this).value();
    }

    /** 取引用；不是引用时返回 {@code null}。 */
    default ValueReference reference() {
        return this instanceof Reference reference ? reference.ref() : null;
    }
}
