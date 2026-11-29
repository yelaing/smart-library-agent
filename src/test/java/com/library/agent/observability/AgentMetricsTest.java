package com.library.agent.observability;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

@DisplayName("Agent 指标测试")
class AgentMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AgentMetrics metrics = new AgentMetrics(registry);

    @Test
    @DisplayName("模型调用记录次数、token 与耗时")
    void callModel_shouldRecordTokensAndDuration() {
        ChatModelBase model = mock(ChatModelBase.class);
        ChatResponse response = ChatResponse.builder()
                .usage(new ChatUsage(100, 20, 0.5))
                .build();

        metrics.callModel(model, List.of(), List.of(), GenerateOptions.builder().build(),
                () -> Flux.just(response)).blockLast();

        assertThat(registry.get("agent.model.calls").tag("model", "other").counter().count())
                .isEqualTo(1.0);
        assertThat(registry.get("agent.tokens").tag("model", "other").tag("direction", "input")
                .counter().count()).isEqualTo(100.0);
        assertThat(registry.get("agent.tokens").tag("model", "other").tag("direction", "output")
                .counter().count()).isEqualTo(20.0);
        assertThat(registry.get("agent.model.duration").tag("model", "other").timer().count())
                .isEqualTo(1);
    }

    @Test
    @DisplayName("工具调用按成败分别计数并记录耗时")
    void callTool_shouldRecordOutcomeAndDuration() {
        Toolkit toolkit = mock(Toolkit.class);
        ToolUseBlock use = ToolUseBlock.builder()
                .id("call-1")
                .name("search_book")
                .input(Map.of("keyword", "Java"))
                .build();
        ToolCallParam param = ToolCallParam.builder().toolUseBlock(use).build();
        ToolResultBlock result = ToolResultBlock.builder().id("call-1").name("search_book").build();

        metrics.callTool(toolkit, param, () -> Mono.just(result)).block();
        metrics.callTool(toolkit, param, () -> Mono.error(new IllegalStateException("boom")))
                .onErrorResume(error -> Mono.empty())
                .block();

        assertThat(registry.get("agent.tool.calls").tag("tool", "search_book").tag("outcome", "ok")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("agent.tool.calls").tag("tool", "search_book").tag("outcome", "error")
                .counter().count()).isEqualTo(1.0);
        assertThat(registry.get("agent.tool.duration").tag("tool", "search_book").timer().count())
                .isEqualTo(2);
    }
}
