package com.zwbd.agentnexus.sdui.orchestration.store;

import com.zwbd.agentnexus.sdui.orchestration.run.StepSummary;
import com.zwbd.agentnexus.sdui.orchestration.repo.BusinessRunRepository;
import com.zwbd.agentnexus.sdui.device.contract.DeviceTenantTransactions;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.time.LocalDateTime;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static org.assertj.core.api.Assertions.assertThat;

class JpaBusinessRunStoreTest {
    @Test
    void failureBeforeDispatchIncludesStoppingStepAndPreservesEarlierSteps() {
        var repository = mock(BusinessRunRepository.class);
        var transactions = mock(DeviceTenantTransactions.class);
        org.mockito.Mockito.doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                .when(transactions).execute(org.mockito.ArgumentMatchers.eq("device"),
                        org.mockito.ArgumentMatchers.any(Runnable.class));
        var entity = new com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity();
        var first = new StepSummary(0, "feedback.rgb.off", "device", "ok", Map.of(), null);
        entity.setStepSummaries(JpaBusinessRunStore.stepSummariesToJson(List.of(first)));
        when(repository.findById("run")).thenReturn(java.util.Optional.of(entity));
        var store = new JpaBusinessRunStore(repository, transactions, mock(EntityManager.class));

        store.complete("run", "device", "failed", 1, "ui.show", "loop_guard", null);

        assertThat(entity.getStatus()).isEqualTo("failed");
        assertThat(entity.getStoppedAtIndex()).isEqualTo(1);
        assertThat(JpaBusinessRunStore.stepSummariesFromJson(entity.getStepSummaries())).containsExactly(
                first, new StepSummary(1, "ui.show", null, "failed", Map.of(), "loop_guard"));
    }

    @Test
    void failureWithEmptySummariesPersistsStoppingFact() {
        var repository = mock(BusinessRunRepository.class);
        var transactions = mock(DeviceTenantTransactions.class);
        org.mockito.Mockito.doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                .when(transactions).execute(org.mockito.ArgumentMatchers.eq("device"),
                        org.mockito.ArgumentMatchers.any(Runnable.class));
        var entity = new com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity();
        when(repository.findById("run")).thenReturn(java.util.Optional.of(entity));
        var store = new JpaBusinessRunStore(repository, transactions, mock(EntityManager.class));

        store.complete("run", "device", "failed", 1, "ui.show", "loop_guard", List.of());

        assertThat(entity.getStepSummaries()).containsEntry("1",
                new StepSummary(1, "ui.show", null, "failed", Map.of(), "loop_guard"));
    }

    @Test
    void cancellationMarksStoppedStepFailedWithoutLosingItsDetails() {
        var repository = mock(BusinessRunRepository.class);
        var transactions = mock(DeviceTenantTransactions.class);
        org.mockito.Mockito.doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                .when(transactions).execute(org.mockito.ArgumentMatchers.eq("device"),
                        org.mockito.ArgumentMatchers.any(Runnable.class));
        var entity = new com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity();
        when(repository.findById("run")).thenReturn(java.util.Optional.of(entity));
        var store = new JpaBusinessRunStore(repository, transactions, mock(EntityManager.class));

        store.complete("run", "device", "failed", 0, "audio.record", "cancelled",
                List.of(new StepSummary(0, "audio.record", "device", "ok", Map.of("captureId", "capture"), null)));

        assertThat(entity.getStepSummaries()).containsEntry("0",
                new StepSummary(0, "audio.record", "device", "failed", Map.of("captureId", "capture"), "cancelled"));
    }

    @Test
    void suspensionCompletesOperationButRetainsSessionAndExpiryDoesNotRewriteItsResult() {
        var repository = mock(BusinessRunRepository.class);
        var transactions = mock(DeviceTenantTransactions.class);
        org.mockito.Mockito.doAnswer(call -> { call.getArgument(1, Runnable.class).run(); return null; })
                .when(transactions).execute(org.mockito.ArgumentMatchers.eq("device"),
                        org.mockito.ArgumentMatchers.any(Runnable.class));
        var entity = new com.zwbd.agentnexus.sdui.orchestration.entity.BusinessRunEntity();
        entity.setStatus("running");
        when(repository.findById("run")).thenReturn(java.util.Optional.of(entity));
        var store = new JpaBusinessRunStore(repository, transactions, mock(EntityManager.class));
        store.suspend("run", "device", 0, 123L, List.of());
        assertThat(entity.getStatus()).isEqualTo("passed");
        assertThat(entity.getCompletedAt()).isNotNull();
        assertThat(entity.getContinuationKind()).isEqualTo("RECORDING");
        store.complete("run", "device", "failed", 0, "audio.record", "expired", List.of());
        assertThat(entity.getStatus()).isEqualTo("passed");
        assertThat(entity.getContinuationKind()).isNull();
    }


    @Test
    void delegatesGlobalRetentionPurgeWithoutChangingCutoff() {
        BusinessRunRepository repository = mock(BusinessRunRepository.class);
        JpaBusinessRunStore store = new JpaBusinessRunStore(repository, mock(DeviceTenantTransactions.class),
                mock(EntityManager.class));
        LocalDateTime cutoff = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(repository.deleteAllTenantsCompletedBefore(cutoff)).thenReturn(4);

        assertThat(store.purgeAllCompletedBefore(cutoff)).isEqualTo(4);

        verify(repository).deleteAllTenantsCompletedBefore(cutoff);
    }

    @Test
    void mapsTypedStepSummariesToJsonbIndexObjectAndRestoresExecutionOrder() {
        StepSummary first = new StepSummary(
                0, "ai.stt", "device-1", "ok", Map.of("chars", 4), null);
        StepSummary second = new StepSummary(
                1, "audio.play", "device-1", "failed", Map.of(), "device_offline");

        Map<String, StepSummary> jsonb = JpaBusinessRunStore.stepSummariesToJson(List.of(first, second));
        Map<String, StepSummary> reversedRaw = new LinkedHashMap<>();
        reversedRaw.put("1", jsonb.get("1"));
        reversedRaw.put("0", jsonb.get("0"));

        assertThat(jsonb).containsKeys("0", "1");
        assertThat(JpaBusinessRunStore.stepSummariesFromJson(reversedRaw)).containsExactly(first, second);
    }
}
