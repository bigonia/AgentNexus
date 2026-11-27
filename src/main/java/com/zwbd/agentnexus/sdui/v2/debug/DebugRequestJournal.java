package com.zwbd.agentnexus.sdui.v2.debug;

import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** In-memory journal of device debug requests. */
@Service
public class DebugRequestJournal {

    private static final int JOURNAL_LIMIT = 200;
    private final Map<String, Deque<DebugJournalEntry>> journals = new ConcurrentHashMap<>();

    /** Record a debug request. The in-memory journal is cleared on restart. */
    public void record(String deviceId, DebugJournalEntry entry) {
        Deque<DebugJournalEntry> journal = journals.computeIfAbsent(deviceId, key -> new ArrayDeque<>());
        synchronized (journal) {
            journal.addFirst(entry);
            while (journal.size() > JOURNAL_LIMIT) {
                journal.removeLast();
            }
        }
    }

    /** Recent requests, newest first. */
    public List<DebugJournalEntry> journal(String deviceId, int limit) {
        Deque<DebugJournalEntry> journal = journals.get(deviceId);
        if (journal == null) {
            return List.of();
        }
        int size = Math.max(1, Math.min(limit, JOURNAL_LIMIT));
        synchronized (journal) {
            return new ArrayList<>(journal).subList(0, Math.min(size, journal.size()));
        }
    }

    /** Find a request by requestId. */
    public Optional<DebugJournalEntry> entry(String deviceId, String requestId) {
        return journal(deviceId, JOURNAL_LIMIT).stream()
                .filter(item -> requestId != null && requestId.equals(item.requestId()))
                .findFirst();
    }
}
