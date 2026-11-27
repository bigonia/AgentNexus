package com.zwbd.agentnexus.sdui.v2.business;

import java.util.List;

/**
 * "该设备当前应该生效的业务配置"的**持久化来源**。
 *
 * <h2>为什么需要这一层</h2>
 * <p>{@code BusinessConfigService} 手里有一份按设备缓存的活动状态，它是"平台认为设备上现在生效什么"
 * 的运行时答案。但它在内存里，平台一重启就空了。空掉之后的表现很隐蔽：</p>
 *
 * <pre>
 * 设备重连 → 握手成功 → 平台在线、能力正常 → 但平台不发任何配置
 *          → 界面还在（设备侧没变）→ 按键毫无反应
 * </pre>
 *
 * <p>而配置本身并没有丢——它就在部署记录的固化内容里。丢的只是"去哪儿找"这一步。</p>
 *
 * <h2>为什么是端口而不是直接依赖部署仓库</h2>
 * <p>{@code business} 是协议域，{@code orchestration} 是业务域，依赖方向只能是
 * 后者指向前者。让协议域去 import 部署实体，会立刻造出包环，也会把"配置存在哪张表"这个业务决定
 * 写死在协议层里。因此这里只声明"我需要能取回一份配置"，由业务域实现。</p>
 *
 * <h2>实现方的两条硬要求</h2>
 * <ol>
 *   <li><b>不得重新准备配置</b>：必须返回当时固化的那一份（含冻结的 token）。重新走
 *       {@code prepare} 会签发新 token，与设备手里那份对不上。</li>
 *   <li><b>必须自己建立租户</b>：调用方是设备消息线程，那里没有 HTTP 上下文，租户会退化成
 *       {@code default}；而部署记录是租户表。不建立租户就会一律查不到——这正是"部署写进
 *       {@code anonymousUser}、运行时解析成 {@code default}"那类缺陷的同族。</li>
 * </ol>
 */
public interface ActiveBusinessSource {

    record ActiveInstance(String instanceId, BusinessConfig config) { }

    /**
     * 取回该设备当前生效的业务配置。
     *
     * @return 无活动部署、部署已停止或内容不可解析时返回空（**不抛异常**：
     *         这是设备重连路径上的一步，为它中断整个初始化不值得，如实返回"没有"即可）
     */
    List<ActiveInstance> activeConfigsOf(String deviceId);
}
