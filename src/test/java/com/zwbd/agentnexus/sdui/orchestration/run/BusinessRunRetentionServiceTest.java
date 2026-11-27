package com.zwbd.agentnexus.sdui.orchestration.run;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class BusinessRunRetentionServiceTest {

    @Test
    void purgesAllCompletedRunsUsingConfiguredRetentionWindow() {
        BusinessRunStore store = mock(BusinessRunStore.class);
        BusinessRunRetentionService service = new BusinessRunRetentionService(store, 30);
        LocalDateTime before = LocalDateTime.now().minusDays(30).minusSeconds(2);

        service.purgeExpiredRuns();

        LocalDateTime after = LocalDateTime.now().minusDays(30).plusSeconds(2);
        verify(store).purgeAllCompletedBefore(argThat(cutoff ->
                !cutoff.isBefore(before) && !cutoff.isAfter(after)));
    }

    @Test
    void clampsInvalidRetentionWindowToAtLeastOneDay() {
        BusinessRunStore store = mock(BusinessRunStore.class);
        BusinessRunRetentionService service = new BusinessRunRetentionService(store, 0);
        LocalDateTime before = LocalDateTime.now().minusDays(1).minusSeconds(2);

        service.purgeExpiredRuns();

        LocalDateTime after = LocalDateTime.now().minusDays(1).plusSeconds(2);
        verify(store).purgeAllCompletedBefore(argThat(cutoff ->
                !cutoff.isBefore(before) && !cutoff.isAfter(after)));
    }
}
