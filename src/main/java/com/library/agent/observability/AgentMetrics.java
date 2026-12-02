package com.library.agent.observability;

import io.agentscope.core.message.Msg;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.model.ChatModelBase;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tracing.Tracer;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 把 AgentScope 的模型/工具调用钩子转成 Micrometer 指标。
 *
 * <p>Tracer 由 AgentScope 在 {@code ChatModelBase} 与 {@code ToolExecutor} 内部调用，
 * 因此不需要改动 Agent 的推理链路。token 只在模型返回了 {@link ChatUsage} 时统计，
 * 未知 provider 的 usage 缺失时保持计数为 0，不做估算。</p>
 */
public class AgentMetrics implements Tracer {

    private final MeterRegistry registry;

    public AgentMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    @Override
    public Flux<ChatResponse> callModel(ChatModelBase model, List<Msg> messages, List<ToolSchema> tools,
                                        GenerateOptions options, Supplier<Flux<ChatResponse>> next) {
        // 原来用 instanceof DashScopeChatModel 判断，换成 OpenAI 兼容后端后 tag 会变成 "other"，
        // 指标就看不出模型差异了。Model 接口本身有 getModelName()，直接用它。
        String modelName = model.getModelName() != null ? model.getModelName() : "other";
        Timer.Sample sample = Timer.start(registry);
        AtomicReference<ChatUsage> usage = new AtomicReference<>();
        return next.get()
                .doOnNext(response -> {
                    if (response.getUsage() != null) {
                        usage.set(response.getUsage());
                    }
                })
                .doFinally(signal -> {
                    sample.stop(registry.timer("agent.model.duration", "model", modelName));
                    registry.counter("agent.model.calls", "model", modelName).increment();
                    ChatUsage used = usage.get();
                    if (used != null) {
                        registry.counter("agent.tokens", "model", modelName, "direction", "input")
                                .increment(used.getInputTokens());
                        registry.counter("agent.tokens", "model", modelName, "direction", "output")
                                .increment(used.getOutputTokens());
                    }
                });
    }

    @Override
    public Mono<ToolResultBlock> callTool(Toolkit toolkit, ToolCallParam param,
                                          Supplier<Mono<ToolResultBlock>> next) {
        String tool = param.getToolUseBlock() == null ? "unknown" : param.getToolUseBlock().getName();
        Timer.Sample sample = Timer.start(registry);
        return next.get()
                .doOnSuccess(result -> registry.counter("agent.tool.calls",
                        "tool", tool, "outcome", "ok").increment())
                .doOnError(error -> registry.counter("agent.tool.calls",
                        "tool", tool, "outcome", "error").increment())
                .doFinally(signal -> sample.stop(registry.timer("agent.tool.duration", "tool", tool)));
    }
}
