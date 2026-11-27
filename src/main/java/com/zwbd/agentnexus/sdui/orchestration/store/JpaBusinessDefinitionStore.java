package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.entity.BusinessDefinitionEntity;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinition;
import com.zwbd.agentnexus.sdui.orchestration.model.BusinessDefinitionCodec;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessDefinitionRepository;
import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDefinitionStore;
import com.zwbd.agentnexus.sdui.orchestration.definition.BusinessDefinitionEditConflictException;
import jakarta.persistence.EntityManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 可编辑业务定义的 JPA 实现。部署运行内容独立保存在部署快照中。
 */
@Slf4j
@Component
public class JpaBusinessDefinitionStore implements BusinessDefinitionStore {

    private final BusinessDefinitionRepository definitions;
    private final EntityManager entityManager;

    public JpaBusinessDefinitionStore(BusinessDefinitionRepository definitions, EntityManager entityManager) {
        this.definitions = definitions;
        this.entityManager = entityManager;
    }

    @Override
    @Transactional
    public Stored save(BusinessDefinition definition, String source, int expectedRevision) {
        // A row lock cannot serialize two first saves while the row is absent. Serialize by
        // business ID first, then take the row lock for existing definitions.
        entityManager.createNativeQuery("select pg_advisory_xact_lock(hashtextextended(:businessId, 0))")
                .setParameter("businessId", definition.id())
                .getSingleResult();
        Map<String, Object> config = BusinessDefinitionCodec.toMap(definition);

        BusinessDefinitionEntity entity = definitions.findByIdForUpdate(definition.id())
                .orElseGet(() -> newDefinition(definition, source));

        int actualRevision = entity.getEditRevision() == null ? 0 : entity.getEditRevision();
        if (actualRevision != expectedRevision) {
            throw new BusinessDefinitionEditConflictException(definition.id());
        }
        int nextRevision = actualRevision + 1;
        entity.setName(definition.name());
        entity.setEditRevision(nextRevision);
        entity.setDefinition(config);
        definitions.save(entity);

        log.info("业务定义已保存: business={}, editRevision={}, source={}, uis={}, flows={}",
                definition.id(), nextRevision, entity.getSource(),
                definition.uis().size(), definition.flows().size());
        return new Stored(BusinessDefinitionCodec.fromMap(config), nextRevision);
    }

    private static BusinessDefinitionEntity newDefinition(BusinessDefinition definition, String source) {
        BusinessDefinitionEntity created = new BusinessDefinitionEntity();
        created.setId(definition.id());
        created.setEditRevision(0);
        created.setSource(source == null || source.isBlank() ? "api" : source);
        return created;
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
        definitions.deleteById(businessId);
        log.info("业务定义已删除: business={}", businessId);
        return true;
    }

    private static Stored toStored(BusinessDefinitionEntity entity) {
        Map<String, Object> config = entity.getDefinition() == null
                ? new LinkedHashMap<>() : entity.getDefinition();
        return new Stored(BusinessDefinitionCodec.fromMap(config),
                entity.getEditRevision() == null ? 0 : entity.getEditRevision());
    }
}
