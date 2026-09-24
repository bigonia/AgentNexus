package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.model.ValueArgument;
import com.zwbd.agentnexus.sdui.orchestration.model.ValueReference;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 值作用域的两条硬要求：**跨续接保留**（业务模型 §5.2"算同一次业务流程，上下文跨续接保留"）
 * 与**结束即释放**（§3），以及平台重启后仍能接着处理同一次业务流程（R9 要落库）。
 */
class InvocationScopeTest {

    @Test
    void valuesSurviveAcrossContinuationsWithinOneInvocation() {
        InvocationScope scope = new InvocationScope("inv-1");

        // 环节一的产出：录音结束
        scope.put(ValueReference.of("capture.audio"), "pcm-bytes");

        // 平台隐含的续接在这里发生（platform.callback），值必须还在
        assertTrue(scope.has("capture.audio"));
        assertEquals("pcm-bytes", scope.get("capture.audio").orElseThrow());

        // 续接之后的一步直接用环节一的产出（§5.2.1 的例子）
        Object resolved = scope.resolve(ValueArgument.of("@capture.audio"));
        assertEquals("pcm-bytes", resolved);
    }

    @Test
    void resolveReturnsLiteralUntouchedAndNullForMissingReference() {
        InvocationScope scope = new InvocationScope();

        assertEquals(255, scope.resolve(ValueArgument.of(255)), "字面量原样返回");
        assertEquals("hi", scope.resolve(ValueArgument.of("hi")), "普通字符串是字面量，不是引用");

        assertNull(scope.resolve(ValueArgument.of("@nobody")),
                "取不到的引用返回 null，**不兜底成空串**——静默兜底会把'引用写错'变成'用起来不对劲'");
        assertFalse(scope.has("nobody"));
    }

    @Test
    void scopeIsReleasedWhenTheInvocationEnds() {
        InvocationScope scope = new InvocationScope();
        scope.put("capture.text", "转写结果");
        assertEquals(1, scope.size());

        scope.clear();

        assertEquals(0, scope.size());
        assertTrue(scope.names().isEmpty());
        assertNull(scope.resolve(ValueArgument.of("@capture.text")), "结束即释放，要跨次使用必须显式保存");
    }

    @Test
    void snapshotAndRestoreCarryTheContextAcrossAPlatformRestart() {
        InvocationScope original = new InvocationScope("inv-restart");
        original.put("capture.audio", "pcm");
        original.put("capture.text", "你好");

        // 落库形态
        Map<String, Object> persisted = original.snapshot();
        assertEquals(Map.of("capture.audio", "pcm", "capture.text", "你好"), persisted);

        // 平台重启后按 invocationId + 快照恢复，续接继续跑
        InvocationScope restored = InvocationScope.restore(original.invocationId(), persisted);
        assertEquals(original.invocationId(), restored.invocationId());
        assertEquals(2, restored.size());
        assertEquals("pcm", restored.resolve(ValueArgument.of("@capture.audio")));
        assertEquals("你好", restored.resolve(ValueArgument.of("@capture.text")));
    }

    @Test
    void triggerSuppliedValuesUseTheSameNameSpaceAsStepOutputs() {
        InvocationScope scope = new InvocationScope();

        // 外部触发器把值交给环节：环节 key = peer.say，值名 = value → @peer.say.value
        scope.put(ValueReference.of("peer.say.value"), "要说的话");

        assertEquals("要说的话", scope.resolve(ValueArgument.of("@peer.say.value")),
                "触发器给的值与步骤产出的值是同一套名字空间（ValueReference 的两种来源）");
    }

    @Test
    void invocationIdentityIsAssignedAndStable() {
        InvocationScope generated = new InvocationScope();
        assertFalse(generated.invocationId().isBlank());
        assertEquals(generated.invocationId(), generated.invocationId());

        assertEquals("explicit", new InvocationScope("explicit").invocationId());
        assertFalse(new InvocationScope("  ").invocationId().isBlank(), "空白 id 回落到自动生成");
        assertThrows(IllegalArgumentException.class, () -> new InvocationScope().put("  ", 1));
    }
}
