package com.zwbd.agentnexus.sdui.orchestration.run;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/** Periodically removes expired terminal run records while preserving in-flight interactions. */
@Slf4j
@Service
public class BusinessRunRetentionService {

    private final BusinessRunStore runs;
    private final int retentionDays;

    public BusinessRunRetentionService(BusinessRunStore runs,
                                       @Value("${sdui.business-runs.retention-days:30}") int retentionDays) {
        this.runs = runs;
        this.retentionDays = Math.max(retentionDays, 1);
    }

    @Scheduled(cron = "${sdui.business-runs.retention-cron:0 20 3 * * *}")
    public void purgeExpiredRuns() {
        LocalDateTime cutoff = LocalDateTime.now().minusDays(retentionDays);
        int deleted = runs.purgeAllCompletedBefore(cutoff);
        if (deleted > 0) {
            log.info("业务执行记录保留清理完成: 删除 {} 条超过 {} 天的终态记录", deleted, retentionDays);
        }
    }
}
