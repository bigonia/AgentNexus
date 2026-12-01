package com.zwbd.agentnexus.sdui.orchestration.resource;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessDeploymentStore;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceCatalogService;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceContentStore;
import com.zwbd.agentnexus.sdui.resource.catalog.ResourceFileCleanupService;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.SduiResourceRepository;
import com.zwbd.agentnexus.sdui.resource.creation.CreationLibraryService;
import com.zwbd.agentnexus.sdui.resource.device.DeviceResourceService;
import com.zwbd.agentnexus.sdui.resource.sync.persistence.ResourceSyncJobRepository;
import com.zwbd.agentnexus.sdui.v2.capability.CapabilityRegistryV2;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class BusinessMaterialContextTest {
    @Test
    void materialAndCatalogServicesStartWithoutCircularReferences() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.setAllowCircularReferences(false);
            context.registerBean(SduiResourceRepository.class, () -> mock(SduiResourceRepository.class));
            context.registerBean(DeviceResourceService.class, () -> mock(DeviceResourceService.class));
            context.registerBean(CapabilityRegistryV2.class, () -> mock(CapabilityRegistryV2.class));
            context.registerBean(BusinessDeploymentStore.class, () -> mock(BusinessDeploymentStore.class));
            context.registerBean(org.springframework.jdbc.core.JdbcTemplate.class, () -> mock(org.springframework.jdbc.core.JdbcTemplate.class));
            context.registerBean(com.fasterxml.jackson.databind.ObjectMapper.class, () -> new com.fasterxml.jackson.databind.ObjectMapper());
            context.registerBean(com.zwbd.agentnexus.sdui.app.artifact.AppArtifactFiles.class,
                    () -> mock(com.zwbd.agentnexus.sdui.app.artifact.AppArtifactFiles.class));
            context.register(com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore.class,
                    com.zwbd.agentnexus.sdui.app.artifact.AppArtifactService.class,
                    com.zwbd.agentnexus.sdui.app.artifact.AppArtifactStore.class);
            context.registerBean(CreationLibraryService.class, () -> mock(CreationLibraryService.class));
            context.registerBean(ResourceContentStore.class, () -> mock(ResourceContentStore.class));
            context.registerBean(ResourceSyncJobRepository.class, () -> mock(ResourceSyncJobRepository.class));
            context.registerBean(ResourceFileCleanupService.class, () -> mock(ResourceFileCleanupService.class));
            context.register(BusinessMaterialService.class, LightSequenceResourceService.class,
                    ResourceCatalogService.class, BusinessMaterialReferenceService.class);
            context.refresh();

            assertThat(context.getBean(BusinessMaterialService.class)).isNotNull();
            assertThat(context.getBean(ResourceCatalogService.class)).isNotNull();
        }
    }
}
