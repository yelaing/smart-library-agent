package com.library.agent.observability;

import io.agentscope.core.tracing.TracerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name = "library.observability.enabled", havingValue = "true", matchIfMissing = true)
public class ObservabilityConfig {

    @Bean
    public AgentMetrics agentMetrics(MeterRegistry registry) {
        AgentMetrics metrics = new AgentMetrics(registry);
        TracerRegistry.register(metrics);
        return metrics;
    }
}
