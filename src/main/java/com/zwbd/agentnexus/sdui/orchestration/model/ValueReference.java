package com.zwbd.agentnexus.sdui.orchestration.model;

/**
 * 值引用：{@code @引用名}。
 *
 * <p>它取代了旧的 {@code {"$ref": nodeId}}（业务模型 §3.2 / 决策 D2）：旧形态引用的是**节点**，
 * 再靠声明的 {@code extractPath} 从节点输出里掏一个值出来；新形态直接引用**值本身**，
 * 引用名就是值名，没有第二个概念。</p>
 *
 * <p>两种来源共用同一套名字空间：</p>
 * <ul>
 *   <li>**步骤产出**：{@code "produces": {"audio": "@capture.audio"}} 注册出 {@code @capture.audio}；</li>
 *   <li>**触发器交给环节的值**：环节 key 为 {@code peer.say}、值名为 {@code value} 时，
 *       环节内可写 {@code @peer.say.value}。</li>
 * </ul>
 *
 * <p>可被引用**不等于**是资源：转换步骤的产出（如 {@code @say.audio}）只在本次交互内可见，
 * 不进资源抽屉（业务模型 §5.5）。</p>
 *
 * @param name 引用名，**不含前导 {@code @}**，形如 {@code capture.audio} / {@code peer.say.value}
 */
public record ValueReference(String name) {

    /** 引用前缀。配置里靠它把"引用"与"字面量文本"区分开。 */
    public static final String PREFIX = "@";

    public ValueReference {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("值引用名不能为空");
        }
        name = name.trim();
    }

    /** 配置文件与 wire 里的形态：{@code @capture.audio}。 */
    public String wire() {
        return PREFIX + name;
    }

    /**
     * 字符串是否是引用。
     *
     * <p>只认前缀，不校验引用名是否真实存在——存在性由 M4 的"引用可解析 + 产出位置"校验负责（R26）。</p>
     */
    public static boolean looksLikeReference(String raw) {
        return raw != null && raw.startsWith(PREFIX) && raw.length() > PREFIX.length();
    }

    /**
     * 解析 {@code @引用名}。
     *
     * @return 不是引用时返回 {@code null}；是引用但名字为空时也返回 {@code null}
     */
    public static ValueReference parse(String raw) {
        if (!looksLikeReference(raw)) {
            return null;
        }
        String name = raw.substring(PREFIX.length()).trim();
        return name.isEmpty() ? null : new ValueReference(name);
    }

    /** 由引用名构造（不带前缀），供产出注册方使用。 */
    public static ValueReference of(String name) {
        return new ValueReference(name);
    }
}
