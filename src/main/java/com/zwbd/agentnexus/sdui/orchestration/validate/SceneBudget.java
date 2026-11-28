package com.zwbd.agentnexus.sdui.orchestration.validate;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.DeviceRole;
import com.zwbd.agentnexus.sdui.orchestration.model.UiResource;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * scene 占用计算：一份业务**会在每台设备上用掉几个 scene**。
 *
 * <h2>为什么单位是"页面"而不是"环节"</h2>
 * <p>终端只有一个主视图，`scene_id` 与页面一起下发、决定此刻生效的规则组。终端的 scene 是
 * **页面**：一个菜单页含多个菜单项只占一格（菜单选中由终端原生上报 token，不查规则组），
 * 按键也归并到页面（同一页面的多个按键 = 同一 scene 下的多条绑定）。因此
 * 「每个页面 = 一台设备上的一个 scene」，按环节数会高估。</p>
 *
 * <p>部署侧 {@code V2DeploymentRuntimeAdapter.groupPageBindings} 已按页面归并，本类让评审侧
 * 与终端记账一致。</p>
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
     * 每个槽位被哪些**页面**占用一格 scene。
     *
     * @return key 恒为枚举的全部取值（没有占用时为**空列表**，不是一个缺键）——缺键会让调用方
     *         在 {@code getOrDefault} 与 {@code get} 之间反复试探，而"没有占用"本身就是结论
     */
    public static Map<DeviceRole, List<String>> scenePages(BusinessDefinition definition) {
        Map<DeviceRole, List<String>> result = new LinkedHashMap<>();
        result.put(DeviceRole.LOCAL, new ArrayList<>());
        result.put(DeviceRole.TARGET, new ArrayList<>());
        for (UiResource ui : definition.uis()) {
            DeviceRole owner = ui.owner() == null ? DeviceRole.LOCAL : ui.owner();
            result.get(owner).add(ui.key());
        }
        Map<DeviceRole, List<String>> immutable = new LinkedHashMap<>();
        result.forEach((role, pages) -> immutable.put(role, Collections.unmodifiableList(pages)));
        return immutable;
    }

    /** 某个槽位占用几格。 */
    public static int count(Map<DeviceRole, List<String>> scenePages, DeviceRole role) {
        List<String> pages = scenePages.get(role);
        return pages == null ? 0 : pages.size();
    }
}
