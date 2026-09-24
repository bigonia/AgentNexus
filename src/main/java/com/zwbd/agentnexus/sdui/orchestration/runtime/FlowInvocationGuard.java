package com.zwbd.agentnexus.sdui.orchestration.runtime;

import com.zwbd.agentnexus.sdui.orchestration.compile.CompileStep;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 自激 / 回环检测（R24）：同一个触发器在一次交互内不得再次激活。
 *
 * <p>它追踪的是"这次交互（{@code invocationId}）里已经激活过哪些动作"，而不是"设备上正在跑什么"。
 * 前者是 R24 的语义——一次交互内部，平台步骤如果再次引回同一个触发器（例如 {@code ui.show}
 * 触发了另一个环节，那个环节又回到当前环节的触发动作），就是自激，应当中止；后者是 M6.5
 * 独占资源串行化要管的事，两个不是同一件事（见 {@code BUSINESS_BUILDING.md} R8/R24）。</p>
 *
 * <h2>为什么是内存态而不是落库</h2>
 * <p>R24 的作用域是**一次交互内**（业务模型 §3：一次交互 = 一个 invocation 值作用域，结束即释放）。
 * 交互结束即释放，内存态与它的生命周期天然一致；落库反而要处理"交互被平台重启截断后残留"的清理。
 * 代价是：平台重启会丢失"正在进行的交互的已激活集合"，但那时交互本身也已经被截断了
 * （{@code InvocationScope} 的落库形态里，未完成的交互在执行记录里是 {@code running} 且无终态），
 * 重启后按 D3 从部署记录重新恢复，自激集合随之重建，语义不漂移。</p>
 */
@Slf4j
@Component
public class FlowInvocationGuard {

    /** {@code invocationId → 已激活的动作名集合}。 */
    private final ConcurrentHashMap<String, Set<String>> triggered = new ConcurrentHashMap<>();

    /**
     * 判定某一步是否构成自激：它的动作在本次交互内已经激活过。
     *
     * <p>判据是**动作名**，不是触发器名——因为平台步骤里"再次引回同一触发器"在环节模型里
     * 表现为"同一个动作再出现一次"（没有独立的触发器实体，触发器就是动作的入口）。</p>
     */
    public boolean isSelfTrigger(String invocationId, CompileStep step) {
        if (invocationId == null || step == null) {
            return false;
        }
        String action = step.action();
        if (action == null && step.step() != null) {
            action = step.step().action();
        }
        if (action == null) {
            return false;
        }
        Set<String> activated = triggered.get(invocationId);
        return activated != null && activated.contains(action);
    }

    /** 标记某一步已激活。幂等。 */
    public void markTriggered(String invocationId, CompileStep step) {
        if (invocationId == null || step == null) {
            return;
        }
        String action = step.action();
        if (action == null && step.step() != null) {
            action = step.step().action();
        }
        if (action == null) {
            return;
        }
        triggered.computeIfAbsent(invocationId, key -> ConcurrentHashMap.newKeySet()).add(action);
    }

    /** 交互结束（无论成败）即释放追踪。幂等。 */
    public void release(String invocationId) {
        if (invocationId != null) {
            triggered.remove(invocationId);
        }
    }

    /** 当前仍在追踪的交互数（可观测性）。 */
    public int activeInvocations() {
        return triggered.size();
    }
}
