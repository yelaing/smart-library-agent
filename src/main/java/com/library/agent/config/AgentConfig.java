package com.library.agent.config;

import com.library.agent.repository.BookRepository;
import com.library.agent.repository.BorrowRecordRepository;
import com.library.agent.repository.TicketLogRepository;
import com.library.agent.repository.TicketRepository;
import com.library.agent.service.RecommendationService;
import com.library.agent.tools.LibraryTool;
import com.library.agent.tools.TicketTool;
import io.agentscope.core.formatter.dashscope.DashScopeChatFormatter;
import io.agentscope.core.formatter.openai.OpenAIChatFormatter;
import io.agentscope.core.model.DashScopeChatModel;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.OpenAIChatModel;
import io.agentscope.core.model.transport.HttpTransportConfig;
import io.agentscope.core.model.transport.HttpVersion;
import io.agentscope.core.model.transport.JdkHttpTransport;
import io.agentscope.core.tool.Toolkit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Agent 核心配置 - 手动组装 ReActAgent 的各个组件。
 */
@Configuration
public class AgentConfig {

    private static final Logger log = LoggerFactory.getLogger(AgentConfig.class);

    @Value("${agentscope.dashscope.api-key}")
    private String apiKey;

    @Value("${agentscope.dashscope.model-name:qwen-plus}")
    private String modelName;

    /** 留空走官方地址；压测时指向本地 mock，避免消耗真实额度。 */
    @Value("${agentscope.dashscope.base-url:}")
    private String baseUrl;

    /**
     * 本地微调模型的 OpenAI 兼容地址，留空则走 DashScope。
     *
     * <p>这是「自训模型 → 自部署 → 自应用」那条链路的开关：填上就切到本地服务，
     * 不填就是云端 qwen-plus。切换只改这一行配置，工具、状态机、审计全部复用。</p>
     */
    @Value("${agentscope.local.base-url:}")
    private String localBaseUrl;

    @Value("${agentscope.local.model-name:qwen2.5-1.5b-cs}")
    private String localModelName;

    @Bean
    public Model chatModel() {
        if (localBaseUrl != null && !localBaseUrl.isBlank()) {
            // 本地服务只实现了非流式 responses 里的 tool_calls，因此关掉 stream：
            // 流式下要自己拼 tool_calls 的增量分片，收益不大、出错难查。
            //
            // 必须显式锁 HTTP/1.1：AgentScope 默认会发 `Upgrade: h2c` 做 HTTP/2 明文升级，
            // 而 uvicorn 不支持 h2c。表现是请求到了对端但 body 丢失，
            // FastAPI 直接回 422 `loc:["body"]`，看起来像参数问题，其实是传输层。
            var transport = JdkHttpTransport.builder()
                    .config(HttpTransportConfig.builder()
                            .httpVersion(HttpVersion.HTTP_1_1)
                            .readTimeout(java.time.Duration.ofMinutes(3))
                            .build())
                    .build();
            log.warn("模型后端切换为本地微调服务: {} (model={})，仅用于联调演示", localBaseUrl, localModelName);
            return OpenAIChatModel.builder()
                    .apiKey("local-not-used")
                    .modelName(localModelName)
                    .baseUrl(localBaseUrl)
                    .stream(false)
                    .httpTransport(transport)
                    .formatter(new OpenAIChatFormatter())
                    .build();
        }
        return dashScopeModel();
    }

    private Model dashScopeModel() {
        if (apiKey == null || apiKey.isBlank()) {
            // 显式失败优于静默失败：五个图书工具只通过 LLM tool calling 暴露，
            // 没有其它 HTTP 入口，缺 key 时服务实际不提供任何功能。
            // 若不在这里拦住，AgentScope 只会抛出难懂的 "API key is required"。
            // 单独打一条 ERROR，避免可操作的提示被埋在 Bean 创建的异常链里。
            log.error("DASHSCOPE_API_KEY 未配置，服务无法启动。请复制 .env.example 为 .env 并填入百炼 API Key，"
                    + "或设置环境变量 DASHSCOPE_API_KEY=sk-xxx（获取地址 https://bailian.console.aliyun.com/）");
            throw new IllegalStateException("DASHSCOPE_API_KEY 未配置，服务无法启动");
        }
        var builder = DashScopeChatModel.builder()
                .apiKey(apiKey)
                .modelName(modelName)
                .stream(true)
                .enableThinking(true)
                .formatter(new DashScopeChatFormatter())
                .defaultOptions(GenerateOptions.builder().thinkingBudget(1024).build());
        if (baseUrl != null && !baseUrl.isBlank()) {
            builder.baseUrl(baseUrl);
            log.warn("Chat 模型指向自定义地址: {}（仅用于本地压测，生产环境不应设置）", baseUrl);
        }
        return builder.build();
    }

    /**
     * 抽成独立 Bean：Agent 的 Toolkit 和 MCP Server 复用同一套工具实现，
     * 避免两处各 new 一份、以后改参数校验时漏改。
     */
    @Bean
    public LibraryTool libraryTool(BookRepository bookRepository,
                                   BorrowRecordRepository borrowRecordRepository,
                                   TransactionTemplate transactionTemplate,
                                   RecommendationService recommendationService) {
        return new LibraryTool(bookRepository, borrowRecordRepository, transactionTemplate,
                recommendationService);
    }

    /**
     * 工单工具：和图书工具挂在同一个 Toolkit 上，共用一套 ReAct 循环。
     *
     * <p>两套工具放一个 Agent 而不是拆两个服务，是因为真实场景里用户不会先声明
     * "我要问工单还是问图书"——一句话里可能既抱怨打印机又提资产编号。
     * 注册在一起，模型才能跨域组合；代价是工具描述必须写得足够区分，否则容易选错。</p>
     */
    @Bean
    public TicketTool ticketTool(TicketRepository ticketRepository,
                                 TicketLogRepository ticketLogRepository,
                                 TransactionTemplate transactionTemplate) {
        return new TicketTool(ticketRepository, ticketLogRepository, transactionTemplate);
    }

    @Bean
    public Toolkit toolkit(LibraryTool libraryTool, TicketTool ticketTool,
                           @Value("${agentscope.tools.scope:all}") String scope) {
        Toolkit toolkit = new Toolkit();
        if (!"ticket".equalsIgnoreCase(scope)) {
            toolkit.registerTool(libraryTool);
        }
        if (!"library".equalsIgnoreCase(scope)) {
            toolkit.registerTool(ticketTool);
        }
        log.info("工具注册范围: {} (library={}, ticket={})", scope,
                !"ticket".equalsIgnoreCase(scope), !"library".equalsIgnoreCase(scope));
        return toolkit;
    }
}
