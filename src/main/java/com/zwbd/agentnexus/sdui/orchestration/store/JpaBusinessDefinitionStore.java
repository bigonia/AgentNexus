package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionEntity;
import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionVersionEntity;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessDefinitionRepository;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessDefinitionVersionRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 业务定义与版本快照的 JPA 实现（R9）。
 *
 * <h2>为什么保存必须"两次写入放在一个事务里"</h2>
 * <p>每次保存做两件事：更新"当前定义"行、插入一行不可变的版本快照。二者构成一个不可分割的事实
 * ——版本号是部署记录引用定义的唯一连接键。若只落了一半（比如快照插入失败而当前定义已加版本），
 * 版本号就出现空洞，而空洞意味着某次部署引用了不存在的一版，事后无法重放。</p>
 *
 * <p>因此本类每个写方法都带 {@code @Transactional}：失败时整体回滚，宁可这次保存不生效，
 * 也不能留下"当前版本是 v4、但 v4 的快照不存在"这种状态。</p>
 *
 * <h2>并发下的真正保证在哪里</h2>
 * <p>这里的"先查再插快照"只是减少无谓异常，**唯一性由 {@code (business_id, version)} 上的唯一索引
 * 保证**。两个编辑器同时保存时，后到的那个会撞索引而整个事务回滚——这是一次显式的失败，
 * 好过静默产生两行同一个版本号。</p>
 */
@Slf4j
@Component
public class JpaBusinessDefinitionStore implements BusinessDefinitionStore {

    private final BusinessDefinitionRepository definitions;
    private final BusinessDefinitionVersionRepository versions;

    public JpaBusinessDefinitionStore(BusinessDefinitionRepository definitions,
                                      BusinessDefinitionVersionRepository versions) {
        this.definitions = definitions;
        this.versions = versions;
    }

    @Override
    @Transactional
    public Stored save(BusinessDefinition definition, String source) {
        Map<String, Object> config = BusinessDefinitionCodec.toMap(definition);

        BusinessDefinitionEntity entity = definitions.findById(definition.id())
                .orElseGet(() -> newDefinition(definition, source));

        int nextVersion = (entity.getVersion() == null ? 0 : entity.getVersion()) + 1;
        entity.setName(definition.name());
        entity.setVersion(nextVersion);
        entity.setDefinition(config);
        definitions.save(entity);

        writeSnapshot(definition, config, nextVersion);

        log.info("业务定义已保存: business={}, version={}, source={}, uis={}, flows={}",
                definition.id(), nextVersion, entity.getSource(),
                definition.uis().size(), definition.flows().size());
        // 返回编解码往返后的形态：落库的是什么、读出来就是什么，避免"存了 A 却按 A' 继续跑"
        return new Stored(BusinessDefinitionCodec.fromMap(config), nextVersion);
    }

    private static BusinessDefinitionEntity newDefinition(BusinessDefinition definition, String source) {
        BusinessDefinitionEntity created = new BusinessDefinitionEntity();
        created.setId(definition.id());
        // 版本号留 0，由 save 统一自增到 1，使"新建"与"再存一次"走同一条加版本路径
        created.setVersion(0);
        created.setSource(source == null || source.isBlank() ? "api" : source);
        return created;
    }

    private void writeSnapshot(BusinessDefinition definition, Map<String, Object> config, int version) {
        boolean exists = versions.findByBusinessIdAndVersion(definition.id(), version).isPresent();
        if (exists) {
            // 唯一索引才是真保证，这里只是把"重放同一次保存"变成幂等
            log.debug("版本快照已存在，跳过写入: business={}, version={}", definition.id(), version);
            return;
        }
        BusinessDefinitionVersionEntity snapshot = new BusinessDefinitionVersionEntity();
        snapshot.setBusinessId(definition.id());
        snapshot.setVersion(version);
        snapshot.setName(definition.name());
        snapshot.setDefinition(config);
        versions.save(snapshot);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Stored> find(String businessId) {
        if (businessId == null || businessId.isBlank()) {
            return Optional.empty();
        }
        return definitions.findById(businessId).map(JpaBusinessDefinitionStore::toStored);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BusinessDefinition> findVersion(String businessId, int version) {
        if (businessId == null || businessId.isBlank()) {
            return Optional.empty();
        }
        return versions.findByBusinessIdAndVersion(businessId, version)
                .map(entity -> BusinessDefinitionCodec.fromMap(entity.getDefinition()));
    }

    @Override
    @Transactional(readOnly = true)
    public List<Stored> list() {
        List<Stored> result = new ArrayList<>();
        for (BusinessDefinitionEntity entity : definitions.findAll()) {
            result.add(toStored(entity));
        }
        return result;
    }

    @Override
    @Transactional
    public boolean delete(String businessId) {
        if (businessId == null || businessId.isBlank() || !definitions.existsById(businessId)) {
            return false;
        }
        for (BusinessDefinitionVersionEntity snapshot
                : versions.findByBusinessIdOrderByVersionDesc(businessId)) {
            versions.delete(snapshot);
        }
        definitions.deleteById(businessId);
        log.info("业务定义及其全部版本快照已删除: business={}", businessId);
        return true;
    }

    private static Stored toStored(BusinessDefinitionEntity entity) {
        Map<String, Object> config = entity.getDefinition() == null
                ? new LinkedHashMap<>() : entity.getDefinition();
        return new Stored(BusinessDefinitionCodec.fromMap(config),
                entity.getVersion() == null ? 0 : entity.getVersion());
    }
}
