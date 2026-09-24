package com.zwbd.agentnexus.sdui.orchestration.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 界面资源：{@code uis[]} 的一项。
 *
 * <p>界面是一份**可被引用的资源**，环节只放引用、不内联内容——否则同一个界面（多个按钮都切到它、
 * 本机与对端都显示它）会被复制成多份，改一处不生效（业务模型 §4）。</p>
 *
 * <p>它只描述**静态内容与字段结构**；**值不在界面里写死**，而在"显示它的那一步"用
 * {@link FlowStep#bind()} 绑定——这样同一个界面才能被不同环节用不同的值显示。</p>
 *
 * @param key      界面 key，环节与步骤按它引用
 * @param owner    归属：本机 / 对端；**单设备时可省略，默认本机**（§7）
 * @param template 模板名，**只能从有限模板里选**（可选集合由终端 Schema 的
 *                 {@code surface.ui.sectionTypes} 决定，见台账 M0.7 / M1 说明）
 * @param fields   静态字段：字段名 → 字面值
 */
public record UiResource(String key,
                         DeviceRole owner,
                         String template,
                         Map<String, Object> fields) {

    public UiResource {
        if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("界面 key 不能为空");
        }
        key = key.trim();
        owner = owner == null ? DeviceRole.LOCAL : owner;
        fields = fields == null ? Map.of() : ModelCollections.immutable(fields);
    }

    /**
     * 界面的**初始界面**判定不在这里：第一个配置的界面就是初始界面，不需要单独标记（业务模型 §4）。
     * 顺序由 {@link BusinessDefinition#uis()} 的次序表达。
     */
    public boolean ownedBy(DeviceRole role) {
        return owner == role;
    }

    /** 复制一份并替换归属——镜像（槽位互换）用。 */
    public UiResource withOwner(DeviceRole newOwner) {
        return new UiResource(key, newOwner, template, ModelCollections.mutable(fields));
    }
}
