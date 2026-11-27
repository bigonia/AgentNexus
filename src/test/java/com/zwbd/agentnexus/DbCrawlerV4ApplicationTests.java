package com.zwbd.agentnexus;

import com.zwbd.agentnexus.sdui.orchestration.contract.BusinessRunStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Spring 上下文可加载。
 *
 * <p>关闭 MCP 客户端自动配置：本用例断言的是"Bean 图能装配起来"，不是"外部 MCP 服务可达"。
 * 默认配置里 MCP 命令是 Windows 形态（{@code cmd /c npx ...}），在 macOS 上直接抛
 * {@code Cannot run program "cmd"}，随后 {@code mcpSyncClients} 在 20s 后超时，把一条与代码
 * 无关的环境问题变成构建失败。需要验证 MCP 连通性时单独跑，不放在这条用例里。</p>
 */
@SpringBootTest(properties = {
        "spring.ai.mcp.client.enabled=false",
        // Context assembly never calls these providers; test-only values avoid requiring real credentials.
        "QWEN_API_KEY=test-context-key",
        "DEEPSEEK_API_KEY=test-context-key",
        "OPENAI_API_KEY=test-context-key",
        "JWT_SECRET=test-only-secret-with-sufficient-length-for-context-loading"
})
class DbCrawlerV4ApplicationTests {

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private BusinessRunStore runs;

    @Test
    void contextLoads() {
    }

    @Test
    void retentionDeletesExpiredTerminalRunsAcrossTenantsAndKeepsRunningOrRecentRows() {
        String prefix = "rt-" + UUID.randomUUID().toString().substring(0, 16);
        LocalDateTime now = LocalDateTime.now();
        Timestamp expired = Timestamp.valueOf(now.minusDays(31));
        Timestamp recent = Timestamp.valueOf(now.minusDays(2));
        List<String> ids = List.of(prefix + "-a", prefix + "-b", prefix + "-recent",
                prefix + "-running", prefix + "-running-with-timestamp");
        try {
            insertRun(ids.get(0), "tenant-a", "passed", expired);
            insertRun(ids.get(1), "tenant-b", "failed", expired);
            insertRun(ids.get(2), "tenant-a", "passed", recent);
            insertRun(ids.get(3), "tenant-b", "running", null);
            insertRun(ids.get(4), "tenant-a", "running", expired);

            assertThat(runs.purgeAllCompletedBefore(now.minusDays(30))).isEqualTo(2);
            Integer remaining = jdbc.queryForObject(
                    "select count(*) from sdui_business_run where id in (?, ?, ?, ?, ?)", Integer.class,
                    ids.toArray());
            assertThat(remaining).isEqualTo(3);
        } finally {
            jdbc.update("delete from sdui_business_run where id in (?, ?, ?, ?, ?)", ids.toArray());
        }
    }

    private void insertRun(String id, String tenant, String status, Timestamp completedAt) {
        jdbc.update("""
                        insert into sdui_business_run
                        (id, business_id, business_version, completed_at, device_id, status, step_summaries, user_id)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                id, "retention-test-business", 1, completedAt, "retention-test-device", status, "{}", tenant);
    }

}
