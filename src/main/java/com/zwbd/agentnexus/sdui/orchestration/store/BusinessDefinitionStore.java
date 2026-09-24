package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;

import java.util.List;
import java.util.Optional;

/**
 * 业务定义与版本快照的存放处（R9 落库清单的第 1、2 项）。
 *
 * <h2>为什么"当前定义"与"某一版定义"必须是两个方法</h2>
 * <p>D3 的结论是**部署即冻结**：部署记录引用 {@code (businessId, version)}，运行时只读部署记录，
 * 编辑定义**不自动生效**。于是平台必须能同时回答两个不同的问题：</p>
 * <ul>
 *   <li>{@link #find}："这份业务<b>现在</b>长什么样"——编辑器打开时读它；</li>
 *   <li>{@link #findVersion}："这份业务在 <b>v3</b> 时长什么样"——部署记录回看、排障时读它。</li>
 * </ul>
 * <p>只留"当前定义"一张表是答不出第二个问题的：编辑会覆盖它，v3 的部署再也找不到自己的配置。
 * 两个方法对应两张表，也对应这两个不可互相替代的语义。</p>
 *
 * <h2>版本号为什么必须单调递增且不被复用</h2>
 * <p>版本号是部署记录与定义之间**唯一的连接键**。一旦复用（比如"删掉最后一版再存一次"），
 * "这份部署当时跑的是哪一版"就再也答不出来，而这个答案在排障时是不可替代的。
 * 因此 {@link #save} 只管往上加，不提供"覆盖某一版"或"回退版本号"的入口。</p>
 *
 * <h2>实现方必须注意的两件事</h2>
 * <ol>
 *   <li><b>保存与写快照必须在同一个事务里</b>。只写成一半（当前定义更新了、快照没落）
 *       会让版本号出现空洞，而空洞意味着某次部署引用了不存在的一版。</li>
 *   <li>本表是**租户表**（编辑器按登录用户隔离），读写都发生在 HTTP 线程上。
 *       设备线程读它会得到空——这是租户隔离的正确行为，不是缺陷：运行时设计上不读定义，
 *       只读部署记录里冻结的内容（D3）。</li>
 * </ol>
 */
public interface BusinessDefinitionStore {

    /**
     * 一次保存的结果。
     *
     * @param definition 落库后的定义（即 {@code save} 的入参经过编解码往返后的形态）
     * @param version    这次保存产生的版本号；**部署记录要冻结的就是它**
     */
    record Stored(BusinessDefinition definition, int version) {
    }

    /**
     * 保存定义：新建或更新当前版本，并**同时**写下一份不可变的版本快照。
     *
     * <p>新建时版本号为 1；已存在时在当前版本号上自增。返回的版本号是该次保存的结果，
     * 调用方（部署）应把它冻结进部署记录，而不是之后再回来读"当前版本"——那样读到的是
     * 别人后来的编辑。</p>
     *
     * @param source 来源：{@code api}（编辑器保存）/ {@code migrate}（旧模型迁移）
     */
    Stored save(BusinessDefinition definition, String source);

    /** 当前版本；不存在时为空。 */
    Optional<Stored> find(String businessId);

    /**
     * 取回**某一版冻结副本**。
     *
     * @return 该版本不存在时为空。不要用当前定义顶替它——那正是 D3 要避免的漂移。
     */
    Optional<BusinessDefinition> findVersion(String businessId, int version);

    /** 全部定义，按更新时间倒序。编辑器列表用。 */
    List<Stored> list();

    /** 删除定义**及其全部版本快照**。已部署过的业务不应被删除，由调用方（M8）把关。 */
    boolean delete(String businessId);
}
