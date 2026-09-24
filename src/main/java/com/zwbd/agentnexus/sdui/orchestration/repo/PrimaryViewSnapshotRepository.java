package com.zwbd.agentnexus.sdui.orchestration.repo;

import com.zwbd.agentnexus.sdui.orchestration.entity.PrimaryViewSnapshotEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

/**
 * 主视图快照仓库，主键即 {@code deviceId}。
 *
 * <p>不是租户表（见实体类注释），因此设备线程（无租户）能直接读写——这正是"重启后接着推"能成立的前提。</p>
 */
public interface PrimaryViewSnapshotRepository extends JpaRepository<PrimaryViewSnapshotEntity, String> {

    List<PrimaryViewSnapshotEntity> findByUserId(String userId);

    /**
     * 按主键删除，不存在时**静默无操作**（返回 0 行）。
     *
     * <p>不用派生的 {@code deleteByDeviceId}：它会先 {@code select} 再逐行 {@code delete}，
     * 而"丢弃一个不存在的快照"是正常路径（设备断开、业务清理、切到图片都可能在无快照时调用），
     * 不该为它多走一次查询。</p>
     */
    @Modifying
    @Query("delete from PrimaryViewSnapshotEntity e where e.deviceId = :deviceId")
    int deleteByDeviceId(@Param("deviceId") String deviceId);
}
