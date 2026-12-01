package com.zwbd.agentnexus.sdui.app.external;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentDeploymentService.OperationFailure;
import com.zwbd.agentnexus.sdui.app.artifact.AppArtifactStore;
import com.zwbd.agentnexus.sdui.app.runtime.AppRunStore;
import com.zwbd.agentnexus.sdui.scene.TerminalSceneStore;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in PostgreSQL checks; creates and drops only its own randomly named schema. */
@EnabledIfEnvironmentVariable(named = "APP_UNIFICATION_TEST_DB_URL", matches = ".+")
class AppExternalDatabaseTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static JdbcTemplate root;
    private static JdbcTemplate jdbc;
    private static String schema;
    private AppExternalStore store;
    private AppRunStore runs;
    private AppExternalStore.Grant grant;

    @BeforeAll static void migrate() throws Exception {
        String url = System.getenv("APP_UNIFICATION_TEST_DB_URL");
        root = new JdbcTemplate(new DriverManagerDataSource(url, System.getProperty("user.name"), ""));
        schema = "unification_" + UUID.randomUUID().toString().replace("-", "");
        root.execute("CREATE SCHEMA " + schema);
        var datasource = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "currentSchema=" + schema, System.getProperty("user.name"), "");
        jdbc = new JdbcTemplate(datasource);
        jdbc.execute("CREATE TABLE platform_user(id varchar(255) PRIMARY KEY, enabled boolean NOT NULL DEFAULT true)");
        jdbc.execute("CREATE TABLE sdui_workflow_v2_run(id varchar(64) PRIMARY KEY)");
        for (String migration : List.of("V16__terminal_scenes.sql", "V34__workflow_processing_tasks.sql", "V35__workflow_processor_revisions.sql",
                "V50__unified_app_definitions.sql", "V51__unified_app_installation.sql", "V52__unified_app_runtime.sql",
                "V53__unified_app_artifact.sql", "V54__unified_app_checkpoint.sql", "V55__unified_app_terminal_projection.sql", "V56__unified_app_external_access.sql")) {
            try (var input = AppExternalDatabaseTest.class.getResourceAsStream("/db/migration/" + migration)) {
                assertNotNull(input, migration); jdbc.execute(new String(input.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
    }

    @AfterAll static void cleanup() { if (root != null && schema != null) root.execute("DROP SCHEMA " + schema + " CASCADE"); }

    @BeforeEach void seed() {
        jdbc.execute("TRUNCATE platform_user,sdui_workflow_v2_run,sdui_workflow_task,sdui_workflow_processor,sdui_terminal_scene_config CASCADE");
        jdbc.update("INSERT INTO platform_user(id) VALUES ('owner')");
        jdbc.update("INSERT INTO sdui_app(id,user_id,definition) VALUES ('app','owner','{}')");
        jdbc.update("INSERT INTO sdui_app_installation(id,user_id,app_id,revision,role_bindings) VALUES ('installation','owner','app',1,'{}')");
        runs = new AppRunStore(jdbc, JSON);
        var target = new AppExternalStore(jdbc, JSON, runs);
        var proxy = new ProxyFactory(target);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(jdbc.getDataSource()), new AnnotationTransactionAttributeSource()));
        store = (AppExternalStore) proxy.getProxy();
        store.insert("grant", "owner", "installation", 1, "a".repeat(64), JSON.valueToTree(List.of("echo")), true, Instant.now().plusSeconds(3600));
        grant = store.resolve("installation", "a".repeat(64));
        GlobalContext.set(GlobalContext.KEY_USER_ID, "owner");
    }

    @AfterEach void clear() { GlobalContext.clear(); }

    @Test void concurrentDuplicateRequestsCommitExactlyOneRunAndReceipt() throws Exception {
        var pool = Executors.newFixedThreadPool(2);
        var start = new CountDownLatch(1);
        try {
            Callable<AppExternalStore.Reservation> action = () -> {
                start.await();
                return store.reserve(grant, "request", "echo", JSON.valueToTree(Map.of("value", "same")), "operation", JSON.createObjectNode());
            };
            var first = pool.submit(action); var second = pool.submit(action); start.countDown();
            var one = first.get(10, TimeUnit.SECONDS); var two = second.get(10, TimeUnit.SECONDS);
            assertEquals(one.runId(), two.runId()); assertNotEquals(one.created(), two.created());
            assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM sdui_app_run", Long.class));
            assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM sdui_app_external_request", Long.class));
            assertEquals("grant", runs.context("owner", one.runId()).path("externalGrantId").asText());
        } finally { pool.shutdownNow(); }
    }

    @Test void reusingRequestWithDifferentInputFailsWithoutCreatingAnotherRun() {
        store.reserve(grant, "request", "echo", JSON.valueToTree(Map.of("value", 1)), "operation", JSON.createObjectNode());
        var failure = assertThrows(OperationFailure.class, () -> store.reserve(grant, "request", "echo", JSON.valueToTree(Map.of("value", 2)), "operation", JSON.createObjectNode()));
        assertEquals("request_conflict", failure.code);
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM sdui_app_run", Long.class));
    }

    @Test void revokedGrantsCannotResolveOrAdmitNewRuns() {
        store.revoke("owner", "installation", "grant");
        assertThrows(OperationFailure.class, () -> store.resolve("installation", "a".repeat(64)));
        assertThrows(OperationFailure.class, () -> store.reserve(grant, "request", "echo", JSON.createObjectNode(), "operation", JSON.createObjectNode()));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sdui_app_run", Long.class));
    }

    @Test void unifiedProcessorTasksCanBeClaimedAndCompletedWithoutResumingLegacyTasks() {
        var run = runs.create("owner", "installation", "operation", JSON.createObjectNode());
        var processing = new com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore(jdbc, JSON);
        var proxy = new ProxyFactory(processing);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(jdbc.getDataSource()), new AnnotationTransactionAttributeSource()));
        processing = (com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore) proxy.getProxy();
        processing.saveProcessor("processor", 0, "processor", JSON.createObjectNode(), JSON.createObjectNode(), false, true);
        processing.addWorker("worker", "processor", 1, "worker", "c".repeat(64), Instant.now().plusSeconds(3600));
        jdbc.update("INSERT INTO sdui_workflow_v2_run(id) VALUES ('legacy-run')");
        jdbc.update("""
                INSERT INTO sdui_workflow_task(id,user_id,run_id,workflow_id,trace_index,processor_id,processor_revision,input,output_schema,retry_safe,expires_at,created_at)
                VALUES ('legacy-task','owner','legacy-run','legacy',0,'processor',1,'{}','{}',false,now()+interval '1 hour',now()-interval '1 minute')
                """);
        jdbc.update("INSERT INTO sdui_workflow_checkpoint(run_id,user_id,workflow_id,task_id,snapshot,expires_at) VALUES ('legacy-run','owner','legacy','legacy-task','{}',now()+interval '1 hour')");
        String taskId = processing.suspendApp("owner", run.id(), "installation", "operation", "processor", 1, "step", 0, JSON.createObjectNode(), JSON.createObjectNode(), 60);
        var worker = new com.zwbd.agentnexus.sdui.workflow.WorkflowProcessingStore.Worker("worker", "owner", "processor", 1);
        var claimed = processing.claim(worker, "test");
        assertNotNull(claimed); assertEquals(taskId, claimed.id());
        assertEquals("app", jdbc.queryForObject("SELECT run_domain FROM sdui_workflow_task WHERE id=?", String.class, taskId));
        processing.complete(claimed, JSON.createObjectNode(), "");
        assertEquals("ready", new com.zwbd.agentnexus.sdui.app.runtime.AppCheckpointStore(jdbc, JSON).get("owner", run.id()).state());
        assertEquals("pending", jdbc.queryForObject("SELECT state FROM sdui_workflow_task WHERE id='legacy-task'", String.class));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sdui_workflow_v2_run WHERE id=?", Long.class, run.id()));
    }

    @Test void artifactHoldsAreIdempotentAndReleaseAllowsReclamation() {
        var artifacts = new AppArtifactStore(jdbc);
        var artifact = artifacts.insert("owner", "audio", "audio/pcm", 2, "b".repeat(64), Instant.now().minusSeconds(60));
        assertEquals(artifacts.retain("owner", artifact.id(), "run:test"), artifacts.retain("owner", artifact.id(), "run:test"));
        assertEquals(0, artifacts.reclaimExpired("owner", Instant.now()));
        artifacts.releaseHolder("owner", "run:test");
        assertEquals(1, artifacts.reclaimExpired("owner", Instant.now()));
    }

    @Test void deviceHomeAndOrderUseTheSamePersistedNavigationSettings() {
        var navigation = new TerminalSceneStore(jdbc, JSON);
        navigation.configureApps("device", "owner", new TerminalSceneStore.Settings(true, null, List.of("installation"), null), "installation");
        assertEquals("installation", navigation.home("device"));
        assertEquals(List.of("installation"), navigation.settings("device").order());
    }
    @Test void aFailedPreflightCannotBeRestoredFromAnOlderFrozenProjection() {
        var installations = new com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore(jdbc, JSON);
        jdbc.update("INSERT INTO sdui_app_install_device(installation_id,device_id,role,status) VALUES ('installation','device','local','ready')");
        installations.saveProjection("installation", "device", JSON.valueToTree(Map.of("config", Map.of(), "routes", Map.of())));
        assertEquals(1, installations.activeForDevice("owner", "device").size());
        assertFalse(installations.runtimeReady("installation"));
        installations.deviceResult("installation", "device", true, null);
        assertTrue(installations.runtimeReady("installation"));
        installations.deviceState("installation", new com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore.DeviceState("device", "local", "failed", "unsupported"));
        assertTrue(installations.activeForDevice("owner", "device").isEmpty());
        assertFalse(installations.runtimeReady("installation"));
    }

    @Test void materialRetentionFollowsFrozenInstalledRevisionsRatherThanNewDrafts() {
        var installations = new com.zwbd.agentnexus.sdui.app.installation.AppInstallationStore(jdbc, JSON);
        jdbc.update("INSERT INTO sdui_app_revision(app_id,user_id,revision,definition) VALUES ('app','owner',1,?::jsonb)",
                JSON.valueToTree(Map.of("operations", Map.of("play", Map.of("steps", List.of(Map.of("with", Map.of("resourceId", "frozen-material"))))))).toString());
        jdbc.update("UPDATE sdui_app SET definition=?::jsonb WHERE id='app'", JSON.valueToTree(Map.of("resourceId", "new-draft-material")).toString());
        assertTrue(installations.referencesResource("owner", "frozen-material"));
        assertFalse(installations.referencesResource("owner", "new-draft-material"));
        installations.uninstall("owner", "installation");
        assertFalse(installations.referencesResource("owner", "frozen-material"));
    }

}
