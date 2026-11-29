package com.library.agent.mcp;

import com.library.agent.tools.LibraryTool;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.HttpServletStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import jakarta.servlet.http.HttpServlet;
import java.util.Map;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 只读 MCP Server：把查书、查库存、语义推荐暴露给 Claude Desktop / Cursor 等 MCP 客户端。
 *
 * <p>刻意不暴露 borrow_book / return_book：MCP 客户端是外部进程，
 * 一旦允许写操作，任何拿到 URL 的客户端都能改馆藏状态。
 * 写操作仍只通过站内 Agent 的工具调用完成，并受悲观锁与参数校验保护。</p>
 */
@Configuration
@ConditionalOnProperty(name = "library.mcp.enabled", havingValue = "true", matchIfMissing = true)
public class McpServerConfig {

    private static final String SEARCH_SCHEMA = """
            {"type":"object","properties":{"keyword":{"type":"string",\
            "description":"书名关键词，支持模糊匹配"}},"required":["keyword"]}""";

    private static final String STOCK_SCHEMA = """
            {"type":"object","properties":{"isbn":{"type":"string",\
            "description":"图书 ISBN，10 位或 13 位"}},"required":["isbn"]}""";

    private static final String RECOMMEND_SCHEMA = """
            {"type":"object","properties":{"query":{"type":"string",\
            "description":"用户的阅读需求，如“想学并发编程”"}},"required":["query"]}""";

    @Bean
    public HttpServletStreamableServerTransportProvider mcpTransportProvider() {
        return HttpServletStreamableServerTransportProvider.builder()
                .jsonMapper(McpJsonMapper.getDefault())
                .mcpEndpoint("/mcp")
                .build();
    }

    @Bean
    public ServletRegistrationBean<HttpServlet> mcpServlet(
            HttpServletStreamableServerTransportProvider transportProvider) {
        return new ServletRegistrationBean<>(transportProvider, "/mcp/*");
    }

    @Bean
    public McpSyncServer mcpServer(HttpServletStreamableServerTransportProvider transportProvider,
                                   LibraryTool libraryTool) {
        return McpServer.sync(transportProvider)
                .serverInfo("smart-library-agent", "1.0.0")
                .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
                .tools(
                        toolSpec("search_books", "搜索图书", "按书名关键词搜索馆藏图书",
                                SEARCH_SCHEMA, args -> libraryTool.searchBook(stringArg(args, "keyword"))),
                        toolSpec("query_stock", "查询库存", "按 ISBN 精确查询库存状态和馆藏位置",
                                STOCK_SCHEMA, args -> libraryTool.queryStock(stringArg(args, "isbn"))),
                        toolSpec("recommend_books", "推荐图书", "根据阅读需求做语义推荐",
                                RECOMMEND_SCHEMA, args -> libraryTool.recommendBook(stringArg(args, "query"))))
                .build();
    }

    /**
     * 设置 MCP_AUTH_TOKEN 后才启用 Bearer 校验；不设置时保持本地开箱即用。
     * 部署到公网必须设置，否则任何知道 /mcp 地址的人都能读馆藏。
     */
    @Bean
    public FilterRegistrationBean<McpAuthFilter> mcpAuthFilter(@Value("${MCP_AUTH_TOKEN:}") String token) {
        FilterRegistrationBean<McpAuthFilter> registration = new FilterRegistrationBean<>(new McpAuthFilter(token));
        registration.addUrlPatterns("/mcp", "/mcp/*");
        registration.setName("mcpAuthFilter");
        return registration;
    }

    private static McpServerFeatures.SyncToolSpecification toolSpec(
            String name, String title, String description, String schema,
            Function<Map<String, Object>, String> handler) {
        McpSchema.Tool tool = McpSchema.Tool.builder()
                .name(name)
                .title(title)
                .description(description)
                .inputSchema(McpJsonMapper.getDefault(), schema)
                .annotations(new McpSchema.ToolAnnotations(title, true, false, true, false, null))
                .build();
        return McpServerFeatures.SyncToolSpecification.builder()
                .tool(tool)
                .callHandler((exchange, request) -> McpSchema.CallToolResult.builder()
                        .addTextContent(handler.apply(request.arguments()))
                        .isError(false)
                        .build())
                .build();
    }

    private static String stringArg(Map<String, Object> arguments, String name) {
        if (arguments == null) {
            return null;
        }
        Object value = arguments.get(name);
        return value == null ? null : value.toString();
    }
}
