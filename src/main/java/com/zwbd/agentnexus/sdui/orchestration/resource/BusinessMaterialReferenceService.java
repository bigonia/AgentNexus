package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/** Catalog retention follows the installed immutable App revision, including disabled installations. */
@Service
@RequiredArgsConstructor
public class BusinessMaterialReferenceService {
    private final AppInstallationStore apps;

    public void assertCatalogRemovable(String resourceId) {
        if (apps.referencesResource(GlobalContext.getUserId(), resourceId)) {
            throw new IllegalArgumentException("素材仍被统一安装的冻结修订引用，请先卸载相关安装");
        }
    }
}
