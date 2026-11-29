package com.library.agent.eval;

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
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * 评估专用的 Tracer：记录每次模型调用的 token/耗时和每次工具调用的名称/入参/成败/耗时。
 *
 * <p>AgentScope 的 TracerRegistry 是全局单例，评估期间不注册生产用的 AgentMetrics，
 * 避免两套采集互相覆盖。测试结束后恢复成 NoopTracer。</p>
 */
public final class RecordingTracer implements Tracer {

    public record ModelCall(int inputTokens, int outputTokens, long durationMillis) {
    }

    public record ToolCall(String name, Map<String, Object> input, boolean success, long durationMillis) {
    }

    private static final RecordingTracer INSTANCE = new RecordingTracer();

    private final List<ModelCall> modelCalls = new CopyOnWriteArrayList<>();
    private final List<ToolCall> toolCalls = new CopyOnWriteArrayList<>();

    private RecordingTracer() {
    }

    public static RecordingTracer get() {
        return INSTANCE;
    }

    public void clear() {
        modelCalls.clear();
        toolCalls.clear();
    }

    public List<ModelCall> modelCalls() {
        return List.copyOf(modelCalls);
    }

    public List<ToolCall> toolCalls() {
        return List.copyOf(toolCalls);
    }

    public List<String> toolNames() {
        return toolCalls.stream().map(ToolCall::name).toList();
    }

    public long totalTokens() {
        return modelCalls.stream().mapToLong(call -> call.inputTokens() + call.outputTokens()).sum();
    }

    public long totalModelMillis() {
        return modelCalls.stream().mapToLong(ModelCall::durationMillis).sum();
    }

    @Override
    public Flux<ChatResponse> callModel(ChatModelBase model, List<Msg> messages, List<ToolSchema> tools,
                                        GenerateOptions options,
                                        Supplier<Flux<ChatResponse>> next) {
        long start = System.nanoTime();
        AtomicReference<ChatUsage> usage = new AtomicReference<>();
        return next.get()
                .doOnNext(response -> {
                    if (response.getUsage() != null) {
                        usage.set(response.getUsage());
                    }
                })
                .doFinally(signal -> {
                    ChatUsage used = usage.get();
                    modelCalls.add(new ModelCall(
                            used == null ? 0 : used.getInputTokens(),
                            used == null ? 0 : used.getOutputTokens(),
                            elapsedMillis(start)));
                });
    }

    @Override
    public Mono<ToolResultBlock> callTool(Toolkit toolkit, ToolCallParam param,
                                          Supplier<Mono<ToolResultBlock>> next) {
        long start = System.nanoTime();
        String name = param.getToolUseBlock().getName();
        Map<String, Object> input = param.getToolUseBlock().getInput();
        return next.get()
                .doOnSuccess(result -> toolCalls.add(
                        new ToolCall(name, input, true, elapsedMillis(start))))
                .doOnError(error -> toolCalls.add(
                        new ToolCall(name, input, false, elapsedMillis(start))));
    }

    private static long elapsedMillis(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
