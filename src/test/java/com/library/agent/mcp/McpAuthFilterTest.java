package com.library.agent.mcp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

@DisplayName("MCP Bearer 鉴权过滤器测试")
class McpAuthFilterTest {

    @Test
    @DisplayName("未设置 token 时直接放行，本地开箱即用")
    void doFilter_shouldPassThrough_whenTokenNotConfigured() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new McpAuthFilter(" ").doFilter(request(null), response, chain);

        assertNotNull(chain.getRequest(), "未配置 token 时不应拦截请求");
        assertEquals(200, response.getStatus());
    }

    @Test
    @DisplayName("缺少 Authorization 头时返回 401")
    void doFilter_shouldReject_whenHeaderMissing() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new McpAuthFilter("secret-token").doFilter(request(null), response, chain);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest(), "未授权请求不应进入 MCP 处理链");
    }

    @Test
    @DisplayName("Bearer token 不正确时返回 401")
    void doFilter_shouldReject_whenTokenWrong() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new McpAuthFilter("secret-token").doFilter(request("Bearer wrong"), response, chain);

        assertEquals(401, response.getStatus());
        assertNull(chain.getRequest());
    }

    @Test
    @DisplayName("Bearer token 正确时放行")
    void doFilter_shouldPassThrough_whenTokenMatches() throws Exception {
        MockFilterChain chain = new MockFilterChain();
        MockHttpServletResponse response = new MockHttpServletResponse();

        new McpAuthFilter("secret-token").doFilter(request("Bearer secret-token"), response, chain);

        assertNotNull(chain.getRequest());
        assertEquals(200, response.getStatus());
    }

    private static MockHttpServletRequest request(String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/mcp");
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }
}
