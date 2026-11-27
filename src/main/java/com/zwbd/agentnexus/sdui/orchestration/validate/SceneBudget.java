package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.Flow;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowEntry;
import com.zwbd.agentnexus.sdui.orchestration.model.FlowStep;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * scene 占用计算：一份业务**会在每台设备上用掉几个 scene**。
 *
 * <h2>为什么单位是"环节"而不是"界面"</h2>
 * <p>终端只有一个主视图，`scene_id` 与视图一起下发、决定此刻生效的规则组。业务模型 §4 允许
 * "沿用当前界面"——同一个界面上换一个环节，外观不变、**规则组换掉**。既然规则组换掉了，
 * 它就必须是另一个 `scene_id`。所以「带规则的每个环节 = 一台设备上的一个 scene」（§15.7），
 * 而不是"一个界面一个 scene"：按界面数会低估。</p>
 *
 * <h2>什么算"这个环节在这台设备上占了规则"</h2>
 * <ul>
 *   <li><b>设备触发器</b>：它挂在某个界面上（{@code entry.ui}），那个界面的 {@code owner} 就是占用的设备。
 *       界面 key 解析不出来时按**本机**算——{@code owner} 省略即本机是 §7 的默认，
 *       而"界面不存在"另有单独的报错，不在这里合并。</li>
 *   <li><b>落在设备上的步骤</b>（带 {@code target}）：这一步要在那台设备上执行，因此那台设备要有入口。
 *       对端的终端动作由平台"自动生成入口并远程进入"（§14 平台承担表），入口就在这一台设备上占一格。</li>
 *   <li><b>纯平台环节</b>（不占屏幕、不落设备）一个都不占——这正是"纯平台环节可以没有界面"（R15）的由来。</li>
 * </ul>
 *
 * <h2>为什么额度校验要"整机记账"而不是只看这一份业务</h2>
 * <p>整机上限 8（终端约定），而一台设备可以装多个业务。只看本业务的话，两个各占 5 的业务
 * 都能通过校验，装上去时第二个才发现装不下——那时用户已经在改别人的配置了。
 * 因此本类只算"本业务占几个"，累加与判定在
 * {@link BusinessConfigChecker} 里按 {@code 已占用 + 本业务 ≤ 8} 做。</p>
 */
public final class SceneBudget {

    public static final int DEVICE_SCENE_LIMIT = 8;

    private SceneBudget() {
    }

    /**
     * 每个槽位被哪些环节占用了一格 scene。
     *
     * @return key 恒为枚举的全部取值（没有占用时为**空列表**，不是一个缺键）——缺键会让调用方
     *         在 {@code getOrDefault} 与 {@code get} 之间反复试探，而"没有占用"本身就是结论
     */
    public static Map<DeviceRole, List<String>> sceneFlows(BusinessDefinition definition) {
        Map<DeviceRole, List<String>> result = new LinkedHashMap<>();
        result.put(DeviceRole.LOCAL, new ArrayList<>());
        result.put(DeviceRole.TARGET, new ArrayList<>());

        for (Flow flow : definition.flows()) {
            boolean local = false;
            boolean target = false;

            FlowEntry entry = flow.entry();
            if (entry != null && entry.isDevice()) {
                if (ownerOf(definition, entry.ui()) == DeviceRole.TARGET) {
                    target = true;
                } else {
                    local = true;
                }
            }
            for (FlowStep step : flow.steps()) {
                if (step.target() == DeviceRole.TARGET) {
                    target = true;
                } else if (step.target() == DeviceRole.LOCAL) {
                    local = true;
                }
            }

            if (local) {
                result.get(DeviceRole.LOCAL).add(flow.key());
            }
            if (target) {
                result.get(DeviceRole.TARGET).add(flow.key());
            }
        }

        Map<DeviceRole, List<String>> immutable = new LinkedHashMap<>();
        result.forEach((role, flows) -> immutable.put(role, Collections.unmodifiableList(flows)));
        return immutable;
    }

    /** 某个槽位占用几格。 */
    public static int count(Map<DeviceRole, List<String>> sceneFlows, DeviceRole role) {
        List<String> flows = sceneFlows.get(role);
        return flows == null ? 0 : flows.size();
    }

    /** 某份业务在某个槽位上占用几格。 */
    public static int scenesOf(BusinessDefinition definition, DeviceRole role) {
        return count(sceneFlows(definition), role);
    }

    private static DeviceRole ownerOf(BusinessDefinition definition, String uiKey) {
        if (uiKey == null || uiKey.isBlank()) {
            return DeviceRole.LOCAL;
        }
        Optional<UiResource> resource = definition.ui(uiKey.trim());
        return resource.map(UiResource::owner).orElse(DeviceRole.LOCAL);
    }
}
