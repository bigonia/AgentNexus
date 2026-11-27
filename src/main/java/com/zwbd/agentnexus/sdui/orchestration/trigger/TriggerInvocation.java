package com.zwbd.agentnexus.sdui.orchestration.trigger;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueType;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 一次触发调用的标识与入参。
 *
 * <h2>为什么 invocationId 是**派生**的而不是随机生成的</h2>
 * <p>幂等（R8：重复触发器按幂等键去重）要求"同一个幂等键必须算出同一个标识"。若每次现生成随机 id，
 * 去重就只剩"查一张额外的幂等表"这一条路，而那张表与执行记录表会构成两个真值。
 * 确定性派生把"是不是同一次调用"变成一个纯函数，落库只是把结果记下来。</p>
 *
 * <p>参与派生的四样东西各有理由，缺一不可：</p>
 * <ul>
 *   <li>{@code deploymentId} —— 同一个幂等键在**两次部署**里是两次不同的调用（D3：重部署即新实例）；</li>
 *   <li>{@code deviceId} —— 同一个业务装在多台设备上时，它们各自是独立的实例；</li>
 *   <li>{@code source} —— 同一台设备上不同触发器各自去重，互不干扰；</li>
 *   <li>{@code idempotencyKey} —— 调用方给的键。</li>
 * </ul>
 *
 * <p>调用方**不给**幂等键时，退化为随机标识：那意味着调用方自己承担"重复投递就是两次业务"
 * 的语义。这个选择必须显式——把"没给键"也当成一个固定值去重，会让"故意发两次"永远发不出去。</p>
 */
public final class TriggerInvocation {

    private static final String PREFIX = "inv_";
    private static final int HASH_CHARS = 40;
    private static final String SEPARATOR = "|";

    private TriggerInvocation() {
    }

    /**
     * 派生调用标识。
     *
     * @param idempotencyKey 调用方给的幂等键；为空时返回随机标识
     */
    public static String idFor(String deploymentId, String deviceId, String source, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return random();
        }
        String material = join(deploymentId, deviceId, source, idempotencyKey.trim());
        return PREFIX + sha256Hex(material).substring(0, HASH_CHARS);
    }

    /** 无幂等键时使用。 */
    public static String random() {
        return PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    /**
     * 入参校验与规整：**声明了什么就必须给什么，给了未声明的一律拒绝**。
     *
     * <p>拒绝未声明的值而不是忽略，是因为"多给一个"几乎总是把值名写错（{@code text} vs {@code value}）。
     * 静默忽略会让调用方以为生效了，而环节里那个引用解析出来是空的——现象是"界面显示了空格子"，
     * 排查时看不出任何错误。</p>
     */
    public static Validation validate(Map<String, ValueType> declared, Map<String, Object> supplied) {
        Map<String, ValueType> expected = declared == null ? Map.of() : declared;
        Map<String, Object> actual = supplied == null ? Map.of() : supplied;
        List<String> problems = new ArrayList<>();
        Map<String, Object> normalized = new LinkedHashMap<>();

        Set<String> missing = new LinkedHashSet<>();
        expected.forEach((name, type) -> {
            if (!actual.containsKey(name)) {
                missing.add(name);
                return;
            }
            Object value = actual.get(name);
            if (value == null) {
                missing.add(name);
                return;
            }
            String shapeProblem = shapeProblem(type, value);
            if (shapeProblem != null) {
                problems.add("values." + name + "：" + shapeProblem);
                return;
            }
            normalized.put(name, value);
        });
        for (String name : missing) {
            problems.add("values." + name + "：触发器声明了这个值，但调用方没有提供");
        }
        actual.keySet().forEach(name -> {
            if (!expected.containsKey(name)) {
                problems.add("values." + name + "：触发器没有声明这个值（值名可能写错了）");
            }
        });

        return new Validation(normalized, problems);
    }

    /** 校验结果。{@code ok()} 为真时 {@code values} 可直接交给环节使用。 */
    public record Validation(Map<String, Object> values, List<String> problems) {

        public boolean ok() {
            return problems.isEmpty();
        }
    }

    /** 值是否符合契约类型；符合返回 {@code null}，否则返回"期望与实际"的可读描述。 */
    private static String shapeProblem(ValueType type, Object value) {
        if (type == null) {
            // 声明里类型写错了（解码时保留为 null 让 M4 报出来）。此处如实拒绝，不猜一个类型。
            return "触发器声明的值类型无法识别（契约名写错，应由配置期校验拦下）";
        }
        return switch (type) {
            case TEXT -> value instanceof String ? null : "期望文本，实际是 " + kind(value);
            case BOOLEAN -> value instanceof Boolean ? null : "期望布尔值，实际是 " + kind(value);
            case NUMBER -> value instanceof Number ? null : "期望数字，实际是 " + kind(value);
            case SERIES -> value instanceof List<?> list && list.stream().allMatch(Number.class::isInstance)
                    ? null : "期望数字序列，实际是 " + kind(value);
            // 图像与音频按"资源句柄"传入（字符串）；二进制内容通过 artifact ID 或受控 URL 引用。
            // 随资源模型一起定，属于 M7 的能力与契约；在那之前先如实接受字符串并保留原样，
            // 而不是伪造一种格式——伪造的格式会在 M7 落地时变成需要兼容的历史包袱。
            case PRODUCT -> "采集产物只能由业务步骤生成";
            case IMAGE, AUDIO -> value instanceof String ? null : "期望资源句柄（字符串），实际是 " + kind(value);
        };
    }

    private static String kind(Object value) {
        if (value == null) {
            return "空";
        }
        return value.getClass().getSimpleName();
    }

    private static String join(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) {
                sb.append(SEPARATOR);
            }
            sb.append(parts[i] == null ? "" : parts[i]);
        }
        return sb.toString();
    }

    private static String sha256Hex(String material) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(material.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 是 JDK 强制实现的算法，走到这里说明运行环境损坏
            throw new IllegalStateException("运行环境缺少 SHA-256，无法派生调用标识", e);
        }
    }
}
