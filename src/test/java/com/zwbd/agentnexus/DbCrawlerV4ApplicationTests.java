package com.zwbd.agentnexus;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

/**
 * Spring 上下文可加载。
 *
 * <p>关闭 MCP 客户端自动配置：本用例断言的是"Bean 图能装配起来"，不是"外部 MCP 服务可达"。
 * 默认配置里 MCP 命令是 Windows 形态（{@code cmd /c npx ...}），在 macOS 上直接抛
 * {@code Cannot run program "cmd"}，随后 {@code mcpSyncClients} 在 20s 后超时，把一条与代码
 * 无关的环境问题变成构建失败。需要验证 MCP 连通性时单独跑，不放在这条用例里。</p>
 */
@SpringBootTest(properties = "spring.ai.mcp.client.enabled=false")
class DbCrawlerV4ApplicationTests {

    @Test
    void contextLoads() {
    }

}
