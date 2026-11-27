package com.zwbd.agentnexus.sdui.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeploymentManagementService;
import com.zwbd.agentnexus.sdui.orchestration.deploy.DeviceBindings;
import com.zwbd.agentnexus.sdui.orchestration.trigger.FreezeOutcome;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Runs only against an explicitly provided disposable PostgreSQL database, never application configuration. */
@EnabledIfEnvironmentVariable(named = "AGENT_DEPLOYMENT_TEST_DB_URL", matches = ".+")
class AgentDeploymentRequestDatabaseTest {
    private JdbcTemplate jdbc;
    private DeploymentManagementService deployments;
    private AgentDeploymentRequestService service;
    private final DeviceBindings bindings = new DeviceBindings("A", List.of());

    @BeforeEach
    void database() throws Exception {
        var dataSource = new DriverManagerDataSource(System.getenv("AGENT_DEPLOYMENT_TEST_DB_URL"), "agent_test", "");
        jdbc = new JdbcTemplate(dataSource);
        jdbc.execute("drop table if exists sdui_agent_deployment_request, sdui_agent_token, simulated_deployment");
        jdbc.execute("create table sdui_agent_token(id varchar(64))");
        jdbc.execute(new String(new ClassPathResource("db/migration/V24__agent_deployment_access.sql").getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        jdbc.execute("create table simulated_deployment(id varchar(64) primary key)");
        deployments = mock(DeploymentManagementService.class);
        AtomicInteger serial = new AtomicInteger();
        when(deployments.freeze(anyString(), anyString(), anyList(), anyInt())).thenAnswer(call -> {
            String id = "dep-" + serial.incrementAndGet();
            jdbc.update("insert into simulated_deployment(id) values (?)", id);
            return new FreezeOutcome.Frozen(id, "biz", "A", List.of(), List.of(), null, null);
        });
        var target = new AgentDeploymentRequestService(jdbc, deployments, new ObjectMapper());
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor(new DataSourceTransactionManager(dataSource), new AnnotationTransactionAttributeSource()));
        service = (AgentDeploymentRequestService) proxy.getProxy();
        GlobalContext.set(GlobalContext.KEY_USER_ID, "alice");
    }

    @AfterEach
    void clear() { GlobalContext.clear(); }

    @Test
    void migrationDefaultsDeploymentGrantToFalseAndReplaysAcrossServiceCalls() {
        jdbc.update("insert into sdui_agent_token(id) values ('old-token')");
        assertThat(jdbc.queryForObject("select deployment from sdui_agent_token", Boolean.class)).isFalse();
        var first = service.freezeOnce("req", "biz", 2, bindings);
        var replay = service.freezeOnce("req", "biz", 2, bindings);
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.deploymentId()).isEqualTo(first.deploymentId());
        assertThat(service.find("req").orElseThrow().deploymentId()).isEqualTo(first.deploymentId());
        assertThat(jdbc.queryForObject("select count(*) from simulated_deployment", Integer.class)).isEqualTo(1);
    }

    @Test
    void requestIdentityRejectsChangedParametersAndIsIsolatedByAccount() {
        service.freezeOnce("req", "biz", 2, bindings);
        assertThatThrownBy(() -> service.freezeOnce("req", "biz", 3, bindings))
                .isInstanceOfSatisfying(AgentDeploymentService.OperationFailure.class, error -> assertThat(error.code).isEqualTo("request_conflict"));
        GlobalContext.set(GlobalContext.KEY_USER_ID, "bob");
        assertThat(service.find("req")).isEmpty();
        assertThat(service.freezeOnce("req", "biz", 2, bindings).replayed()).isFalse();
        assertThat(jdbc.queryForObject("select count(*) from sdui_agent_deployment_request", Integer.class)).isEqualTo(2);
    }

    @Test
    void failedFreezeRollsBackBothSnapshotAndRequestRecord() {
        doAnswer(call -> {
            jdbc.update("insert into simulated_deployment(id) values ('failed')");
            return FreezeOutcome.rejected("config_invalid", "missing resource", List.of());
        }).when(deployments).freeze(anyString(), anyString(), anyList(), anyInt());
        assertThatThrownBy(() -> service.freezeOnce("req", "biz", 2, bindings)).isInstanceOf(AgentDeploymentService.OperationFailure.class);
        assertThat(jdbc.queryForObject("select count(*) from simulated_deployment", Integer.class)).isZero();
        assertThat(service.find("req")).isEmpty();
    }

    @Test
    void concurrentSameRequestCommitsAtMostOneSnapshotAndCanBeRecovered() throws Exception {
        doAnswer(invocation -> {
            String id = java.util.UUID.randomUUID().toString();
            jdbc.update("insert into simulated_deployment(id) values (?)", id);
            Thread.sleep(150); // Keep the first transaction open while the second waits on its advisory lock.
            return new FreezeOutcome.Frozen(id, "biz", "A", List.of(), List.of(), null, null);
        }).when(deployments).freeze(anyString(), anyString(), anyList(), anyInt());
        var executor = Executors.newFixedThreadPool(2);
        var start = new CyclicBarrier(2);
        try {
            Callable<Object> call = () -> {
                GlobalContext.set(GlobalContext.KEY_USER_ID, "alice");
                try {
                    start.await(5, TimeUnit.SECONDS);
                    try { return service.freezeOnce("req", "biz", 2, bindings); }
                    catch (org.springframework.dao.TransientDataAccessException | AgentDeploymentService.OperationFailure error) { return error; }
                } finally { GlobalContext.clear(); }
            };
            var a = executor.submit(call);
            var b = executor.submit(call);
            Object first = a.get(10, TimeUnit.SECONDS);
            Object second = b.get(10, TimeUnit.SECONDS);
            assertThat(List.of(first, second)).anyMatch(value -> value instanceof AgentDeploymentRequestService.Request);
            var recovered = service.freezeOnce("req", "biz", 2, bindings);
            assertThat(recovered.replayed()).isTrue();
            assertThat(jdbc.queryForObject("select count(*) from simulated_deployment", Integer.class)).isEqualTo(1);
            assertThat(jdbc.queryForObject("select count(*) from sdui_agent_deployment_request", Integer.class)).isEqualTo(1);
        } finally { executor.shutdownNow(); }
    }
}
