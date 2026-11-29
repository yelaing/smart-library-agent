package com.library.agent.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;

/**
 * 用真正的 MCP 客户端走一遍 Streamable HTTP 握手，验证「外部客户端能看到什么」。
 *
 * <p>只断言只读工具：listTools 里出现 borrow_book / return_book 就说明写操作被错误暴露。</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DisplayName("MCP Server 集成测试")
class McpServerIntegrationTest {

    @LocalServerPort
    private int port;

    private McpSyncClient client;

    @BeforeEach
    void connect() {
        HttpClientStreamableHttpTransport transport = HttpClientStreamableHttpTransport
                .builder("http://localhost:" + port)
                .endpoint("/mcp")
                .build();
        client = McpClient.sync(transport)
                .requestTimeout(Duration.ofSeconds(15))
                .initializationTimeout(Duration.ofSeconds(15))
                .build();
        client.initialize();
    }

    @AfterEach
    void close() {
        if (client != null) {
            client.closeGracefully();
        }
    }

    @Test
    @DisplayName("只暴露三个只读工具，不暴露借书/还书")
    void listTools_shouldExposeOnlyReadOnlyTools() {
        var tools = client.listTools().tools();

        Set<String> names = tools.stream().map(McpSchema.Tool::name).collect(Collectors.toSet());
        assertEquals(Set.of("search_books", "query_stock", "recommend_books"), names);
        assertTrue(tools.stream().allMatch(tool -> Boolean.TRUE.equals(tool.annotations().readOnlyHint())),
                "三个工具都必须标记 readOnlyHint=true");
    }

    @Test
    @DisplayName("search_books 能查到种子馆藏")
    void searchBooks_shouldReturnSeedBook() {
        String text = callTool("search_books", Map.of("keyword", "Spring"));

        assertTrue(text.contains("Spring实战"));
    }

    @Test
    @DisplayName("query_stock 返回真实库存状态")
    void queryStock_shouldReturnStockStatus() {
        String text = callTool("query_stock", Map.of("isbn", "9787111636996"));

        assertTrue(text.contains("在馆"));
    }

    @Test
    @DisplayName("recommend_books 在测试环境（向量索引关闭）返回明确的不可用提示")
    void recommendBooks_shouldReportUnavailable_whenVectorIndexDisabled() {
        String text = callTool("recommend_books", Map.of("query", "想学 Java 并发编程"));

        assertTrue(text.contains("暂不可用"));
    }

    private String callTool(String name, Map<String, Object> arguments) {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(name, arguments));
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(McpSchema.TextContent.class::cast)
                .map(McpSchema.TextContent::text)
                .collect(Collectors.joining());
    }
}
