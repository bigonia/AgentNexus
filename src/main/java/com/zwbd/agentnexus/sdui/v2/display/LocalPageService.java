package com.zwbd.agentnexus.sdui.v2.display;

import com.fasterxml.jackson.databind.JsonNode;
import com.zwbd.agentnexus.sdui.v2.business.*;
import com.zwbd.agentnexus.sdui.v2.session.*;
import com.zwbd.agentnexus.sdui.v2.transport.*;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.*;

/** Connection-scoped installed directory and terminal-observed front state. No synthetic front ACKs. */
@Service
@RequiredArgsConstructor
public class LocalPageService {
    public record Front(long generation, String sessionId, String revision, String pageId, String sceneId,
                        boolean local, long frontSeq, long stateSeq, long dataRevision) {
        public Map<String, Object> expected() {
            return Map.of("session_id", sessionId, "revision", revision, "front_seq", frontSeq);
        }
    }
    private record Pack(BusinessConfig config, String revision, Map<String, Object> callerContext) {}
    private final DeviceConnectionRegistry connections;
    private final DeviceTaskExecutor tasks;
    private final com.zwbd.agentnexus.sdui.device.contract.DeviceTenantScope tenants;
    private final DisplaySessionService sessions;
    private final SectionViewResolver sections;
    private final com.zwbd.agentnexus.sdui.scene.TerminalSceneRegistry scenes;
    private final Map<String, Pack> installed = new ConcurrentHashMap<>();
    private final Map<String, Pack> installing = new ConcurrentHashMap<>();
    private final Map<String, Front> fronts = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Map<String, String>>> values = new ConcurrentHashMap<>();
    private final Map<String, Map<String, Long>> dataRevisions = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<PlatformRequestService.Outcome>> patchQueues = new HashMap<>();
    private final Map<String, Map<String, Long>> issuedRevisions = new ConcurrentHashMap<>();
    private final Set<String> uncertainValues = ConcurrentHashMap.newKeySet();
    private final ThreadLocal<Map<String, Map<String, Object>>> expected = ThreadLocal.withInitial(HashMap::new);
    private PlatformRequestService requests;
    @org.springframework.beans.factory.annotation.Autowired
    public void setRequests(@org.springframework.context.annotation.Lazy PlatformRequestService requests) { this.requests = requests; }

    public void staging(String device, BusinessConfig config, String revision) { installing.put(device, new Pack(config, revision, expected.get().get(device))); }
    public void applied(String device, boolean ok) {
        Pack pack = installing.remove(device);
        if (pack == null) return;
        if (!ok) {
            fronts.computeIfPresent(device, (key, front) -> front.revision().equals(pack.revision()) ? null : front);
            return;
        }
        installed.put(device, new Pack(pack.config(), pack.revision(), null));
        if (pack.callerContext() != null) {
            Map<String, Object> context = pack.callerContext();
            long seq = ((Number) context.get("front_seq")).longValue();
            context.put("revision", pack.revision());
            if (seq < 0xffff_ffffL) context.put("front_seq", seq + 1);
        }
        Map<String, Map<String, String>> defaults = new ConcurrentHashMap<>();
        Map<String, Long> revisions = new ConcurrentHashMap<>();
        pack.config().pages().forEach(page -> { defaults.put(page.pageId(), page.values()); revisions.put(page.pageId(), 0L); });
        values.put(device, defaults); dataRevisions.put(device, revisions);
        issuedRevisions.put(device, new ConcurrentHashMap<>()); uncertainValues.remove(device);
        Front front = fronts.get(device);
        if (front != null && !front.revision().equals(pack.revision())) fronts.remove(device, front);
    }
    public Optional<Front> front(String device) {
        Front front = fronts.get(device);
        return front != null && connections.isCurrent(device, front.generation()) ? Optional.of(front) : Optional.empty();
    }
    public Optional<BusinessPage> page(String device, String id) {
        Pack pack = installed.get(device);
        return pack == null ? Optional.empty() : pack.config().pages().stream().filter(page -> page.pageId().equals(id)).findFirst();
    }
    public Object guardBody(String device, String name, Object body) {
        if (!Set.of("display.page.show", "display.page.patch", "display.section.set", "display.image.begin",
                "display.resource.show", "display.canvas.open", "business.trigger").contains(name)) return body;
        Map<String, Object> context = expected.get().get(device);
        if (context == null || !(body instanceof Map<?, ?> source)) return body;
        Map<String, Object> guarded = new LinkedHashMap<>(); source.forEach((key, value) -> guarded.put(key.toString(), value));
        guarded.putIfAbsent("expected", context);
        return guarded;
    }
    /** Bind a received interaction's exact context, not whatever front happens to exist later. */
    public boolean interaction(String device, long generation, JsonNode body, Runnable action) {
        if (!connections.isCurrent(device, generation) || body == null) return false;
        String session = body.path("session_id").asText("");
        String revision = body.path("revision").asText("");
        long seq = unsigned(body.get("front_seq"));
        if (!session.matches("[a-f0-9]{16}") || seq < 0) return false;
        Pack pack = installed.get(device);
        if (pack == null ? !revision.isEmpty() : !pack.revision().equals(revision)) return false;
        Front current = fronts.get(device);
        if (current != null && current.generation() == generation
                && (!current.sessionId().equals(session) || current.frontSeq() > seq)) return false;
        Map<String, Object> previous = expected.get().put(device,
                new ConcurrentHashMap<>(Map.of("session_id", session, "revision", revision, "front_seq", seq)));
        try { action.run(); return true; }
        finally { if (previous == null) expected.get().remove(device); else expected.get().put(device, previous); }
    }
    public void observed(V2Contexts.EventContext context) {
        if (!connections.isCurrent(context.deviceId(), context.generation()) || context.body() == null) return;
        JsonNode body = context.body(); String device = context.deviceId();
        String revision = body.path("revision").asText("");
        Pack pack = installed.get(device), pending = installing.get(device);
        if (!(pack == null && pending == null && revision.isEmpty())
                && (pack == null || !pack.revision().equals(revision)) && (pending == null || !pending.revision().equals(revision))) return;
        String session = body.path("session_id").asText("");
        long seq = unsigned(body.get("front_seq")), state = unsigned(body.get("state_seq")), data = unsigned(body.get("data_revision"));
        if (!session.matches("[a-f0-9]{16}") || seq < 0 || state < 0 || data < 0) return;
        Front next = new Front(context.generation(), session, revision, body.path("page_id").asText(""),
                body.path("scene_id").asText(""), body.path("local").asBoolean(), seq, state, data);
        fronts.compute(device, (key, old) -> {
            if (old != null && old.generation() == next.generation()) {
                if (!old.sessionId().equals(session) && old.frontSeq() != 0xffff_ffffL) return old;
                if (old.sessionId().equals(session) && (old.frontSeq() > seq || old.stateSeq() >= state)) return old;
            }
            return next;
        });
    }
    /** Runs on the device lane; raw event ingestion above remains nonblocking. */
    public void synchronizeView(String device) {
        Front front = front(device).orElse(null);
        if (front == null || !front.local()) return;
        BusinessPage page = page(device, front.pageId()).orElse(null);
        if (page == null) return;
        Map<String, String> current = values.getOrDefault(device, Map.of()).getOrDefault(page.pageId(), page.values());
        if (dataRevisions.getOrDefault(device, Map.of()).getOrDefault(page.pageId(), 0L) < front.dataRevision()) return;
        sessions.beginSection(device); sessions.rememberScene(device, page.sceneId());
        Map<String, Object> snapshot = new LinkedHashMap<>(LocalPageLayout.resolve(page, current));
        snapshot.put("page_id", page.pageId());
        if (page.uiKey() != null) snapshot.put("sectionId", page.uiKey());
        if (page.backPageId() != null) snapshot.put("back_page_id", page.backPageId());
        sections.remember(device, snapshot, page.sceneId()); scenes.viewAccepted(device, page.sceneId());
    }
    public CompletableFuture<PlatformRequestService.Outcome> query(String device) { return requests.send(device, "display.page.status", null); }
    public CompletableFuture<PlatformRequestService.Outcome> show(String device, String id) {
        Pack pack = installed.get(device);
        if (pack == null || page(device, id).isEmpty()) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("page_not_found"));
        return requests.send(device, "display.page.show", Map.of("revision", pack.revision(), "page_id", id));
    }
    public synchronized CompletableFuture<PlatformRequestService.Outcome> patch(String device, String id, Map<String, String> changes) {
        Map<String, String> immutable = Map.copyOf(changes);
        Map<String, Object> context = expected.get().get(device);
        var previous = patchQueues.getOrDefault(device, CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()));
        var next = previous.handle((result, error) -> null).thenCompose(ignored -> withExpected(device, context, () -> patchNow(device, id, immutable)));
        patchQueues.put(device, next);
        next.whenComplete((result, error) -> { synchronized (this) { patchQueues.remove(device, next); } });
        return next;
    }
    private CompletableFuture<PlatformRequestService.Outcome> patchNow(String device, String id, Map<String, String> changes) {
        Pack pack = installed.get(device); BusinessPage page = page(device, id).orElse(null);
        if (pack == null || page == null) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("page_not_found"));
        if (uncertainValues.contains(device)) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("page_values_unknown_reinstall_required"));
        if (changes.isEmpty() || !page.values().keySet().containsAll(changes.keySet()) || changes.values().stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("patch 只接受已声明的非空变量集合和字符串值");
        Map<String, String> merged = new LinkedHashMap<>(values.getOrDefault(device, Map.of()).getOrDefault(id, page.values()));
        merged.putAll(changes); LocalPageLayout.validate(LocalPageLayout.resolve(page, merged));
        Map<String, Long> revisions = issuedRevisions.computeIfAbsent(device, ignored -> new ConcurrentHashMap<>());
        long revision = revisions.getOrDefault(id, 0L) + 1;
        if (revision > 0xffff_ffffL) throw new IllegalArgumentException("数据修订已耗尽，需重新安装");
        // Reserve sequence before sending, so concurrent patches can never reuse a revision.
        revisions.put(id, revision);
        return requests.send(device, "display.page.patch", Map.of("revision", pack.revision(), "page_id", id,
                "data_revision", revision, "values", changes)).thenApply(outcome -> {
            if (outcome.ok() && installed.get(device) == pack) {
                values.computeIfAbsent(device, ignored -> new ConcurrentHashMap<>()).put(id, Map.copyOf(merged));
                dataRevisions.computeIfAbsent(device, ignored -> new ConcurrentHashMap<>()).put(id, revision);
                tasks.execute(device, "display.page.patch.confirmed", () -> tenants.runWith(device, () -> synchronizeView(device)));
            }
            if (outcome.isTimeout() && installed.get(device) == pack) uncertainValues.add(device);
            return outcome;
        });
    }
    public Optional<BusinessPage> matching(String device, String scene, String uiKey, Map<String, Object> body) {
        Pack pack = installed.get(device);
        if (pack == null || uiKey == null) return Optional.empty();
        return pack.config().pages().stream().filter(page -> uiKey.equals(page.uiKey()) || uiKey.equals(page.pageId()))
                .filter(page -> Objects.equals(scene, page.sceneId()))
                .filter(page -> LocalPageLayout.valuesFor(page, body) != null).findFirst();
    }
    public CompletableFuture<PlatformRequestService.Outcome> display(String device, BusinessPage page, Map<String, Object> body) {
        if (uncertainValues.contains(device)) return CompletableFuture.completedFuture(PlatformRequestService.Outcome.failure("page_values_unknown_reinstall_required"));
        Map<String, String> next = LocalPageLayout.valuesFor(page, body);
        Map<String, String> current = values.getOrDefault(device, Map.of()).getOrDefault(page.pageId(), page.values());
        Map<String, Object> caller = expected.get().get(device);
        CompletableFuture<PlatformRequestService.Outcome> update = next.equals(current)
                ? CompletableFuture.completedFuture(PlatformRequestService.Outcome.success()) : patch(device, page.pageId(), next);
        return update.thenCompose(result -> withExpected(device, caller, () -> {
            if (!result.ok()) return CompletableFuture.completedFuture(result);
            Front front = front(device).orElse(null);
            if (front != null && front.local() && front.pageId().equals(page.pageId())) return CompletableFuture.completedFuture(result);
            return show(device, page.pageId());
        }));
    }
    public Map<String, Object> currentExpected(String device) { return expected.get().get(device); }
    public void renderedContext(Map<String, Object> context, long sentSequence) {
        if (context != null && sentSequence >= 0 && sentSequence < 0xffff_ffffL && context instanceof ConcurrentHashMap<?, ?>)
            context.replace("front_seq", sentSequence, sentSequence + 1);
    }
    public <T> T withExpected(String device, Map<String, Object> context, java.util.function.Supplier<T> action) {
        Map<String, Object> previous = context == null ? expected.get().remove(device) : expected.get().put(device, context);
        try { return action.get(); }
        finally { if (previous == null) expected.get().remove(device); else expected.get().put(device, previous); }
    }
    public void acceptedRequest(String device, String name, Object body, long sentSequence) {
        if (!Set.of("display.section.set", "display.page.show", "display.canvas.open").contains(name)
                || !(body instanceof Map<?, ?> map) || !(map.get("expected") instanceof Map<?, ?> raw)) return;
        @SuppressWarnings("unchecked") Map<String, Object> context = (Map<String, Object>) raw;
        if (!(context.get("front_seq") instanceof Number number)) return;
        long seq = sentSequence;
        renderedContext(context, seq);
    }

    private static long unsigned(JsonNode node) {
        return node != null && node.isIntegralNumber() && node.canConvertToLong()
                && node.longValue() >= 0 && node.longValue() <= 0xffff_ffffL ? node.longValue() : -1;
    }
    private void clear(String device) { installed.remove(device); installing.remove(device); fronts.remove(device); values.remove(device); dataRevisions.remove(device); issuedRevisions.remove(device); uncertainValues.remove(device); }
    @EventListener public void disconnected(DeviceDisconnectedEvent event) { clear(event.deviceId()); }
    @EventListener public void takeover(DeviceConnectionTakenOverEvent event) { clear(event.deviceId()); }
    @EventListener public void cleared(BusinessClearedEvent event) { clear(event.deviceId()); }
}
