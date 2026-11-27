package com.zwbd.agentnexus.sdui.resource.catalog;

import com.zwbd.agentnexus.sdui.resource.catalog.persistence.ResourceFileCleanupEntity;
import com.zwbd.agentnexus.sdui.resource.catalog.persistence.ResourceFileCleanupRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
@Slf4j
@RequiredArgsConstructor
public class ResourceFileCleanupService {
    private final ResourceFileCleanupRepository cleanup;
    private final ResourceContentStore contentStore;

    @Transactional
    public void enqueue(String userId, String storageKey) {
        ResourceFileCleanupEntity entry = cleanup.findForUpdate(userId, storageKey)
                .orElseGet(() -> {
                    ResourceFileCleanupEntity created = new ResourceFileCleanupEntity();
                    created.setId(UUID.randomUUID().toString());
                    created.setUserId(userId);
                    created.setStorageKey(storageKey);
                    created.setCreatedAt(LocalDateTime.now());
                    created.setAttempts(0);
                    return created;
                });
        entry.setLastError(null);
        entry.setAttempts(0);
        entry.setNextAttemptAt(LocalDateTime.now());
        cleanup.save(entry);
    }

    @Transactional
    public void cancelPending(String userId, String storageKey) {
        cleanup.findForUpdate(userId, storageKey).ifPresent(cleanup::delete);
    }

    /** Immediate post-commit cleanup shares the row lock used by uploads and the retry worker. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteNow(String userId, String storageKey) {
        ResourceFileCleanupEntity entry = cleanup.findForUpdate(userId, storageKey).orElse(null);
        if (entry != null) deleteLocked(entry, LocalDateTime.now());
    }

    @Scheduled(fixedDelayString = "${sdui.resources.file-cleanup-poll-ms:30000}")
    @Transactional
    public void retryCleanup() {
        LocalDateTime now = LocalDateTime.now();
        for (String userId : cleanup.findUserIds()) {
            for (ResourceFileCleanupEntity entry : cleanup.findByUserIdAndNextAttemptAtBeforeOrderByCreatedAt(userId, now)) {
                deleteLocked(entry, now);
            }
        }
    }

    private void deleteLocked(ResourceFileCleanupEntity entry, LocalDateTime now) {
        try {
            contentStore.delete(entry.getStorageKey());
            cleanup.delete(entry);
        } catch (IOException error) {
            entry.setAttempts(entry.getAttempts() + 1);
            entry.setLastError(truncate(error.getMessage()));
            long delaySeconds = Math.min(3600, 30L << Math.min(7, entry.getAttempts()));
            entry.setNextAttemptAt(now.plusSeconds(delaySeconds));
            cleanup.save(entry);
            log.warn("SD resource file cleanup retry failed: tenant={}, key={}, attempts={}, error={}",
                    entry.getUserId(), entry.getStorageKey(), entry.getAttempts(), error.getMessage());
        }
    }

    private static String truncate(String value) {
        if (value == null || value.isBlank()) return "file_cleanup_failed";
        return value.length() <= 256 ? value : value.substring(0, 256);
    }
}
