# 企业 IT 工单智能助手

基于 **Spring Boot + AgentScope** 的企业 IT 服务台助手。用 ReAct 架构让模型自主调度五个工单工具（查单 / 建单 / 查我的工单 / 升级 / 解决），**状态流转与操作权限写在数据模型层，模型只能通过工具接口读写、碰不到数据库**。

同一套框架另挂了一套图书借阅工具（5 个），作用是**对照实验**：同样的问题，只给模型 1 个工具时它能准确选对，给 10 个工具时它会放弃调用、转去追问用户——工具集规模对模型选择能力的影响，就是这么测出来的。

[![CI](https://github.com/yelaing/it-ticket-agent/actions/workflows/ci.yml/badge.svg)](https://github.com/yelaing/it-ticket-agent/actions/workflows/ci.yml)
[![Agent Eval](https://github.com/yelaing/it-ticket-agent/actions/workflows/eval.yml/badge.svg)](https://github.com/yelaing/it-ticket-agent/actions/workflows/eval.yml)
[![Java](https://img.shields.io/badge/Java-17-orange.svg)](https://adoptium.net/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0.4-green.svg)](https://spring.io/projects/spring-boot)
[![AgentScope](https://img.shields.io/badge/AgentScope-1.0.12-blue.svg)](https://github.com/agentscope-ai/agentscope-java)
[![Coverage](https://img.shields.io/badge/coverage-95%25-brightgreen.svg)](#测试与代码质量)
[![Local LLM](https://img.shields.io/badge/backend-DashScope%20%7C%20self--hosted-purple)](#本地模型后端)

## 演示

![聊天演示](docs/demo.gif)

> GIF 录的是**图书场景**（第二套工具）。工单场景是主要的，实测输出见下。

**工单场景**（命令行实测，模型后端指向本地自部署的 1.5B 微调模型）：

```text
用户：帮我查一下工单 IT-2026-000101 现在是什么状态，处理人是谁

助手：该工单目前处于「处理中」状态，由陈志远负责处理。
      由于超出了首次响应 SLA，建议您联系高级管理员进行紧急升级或催办。
```

状态、处理人、SLA 是否超时三个事实全部来自数据库，不是模型编的。

**图书场景**（GIF 所示）：用户只给主题，Agent 调用 `recommend_book` 检索馆藏，返回三本书的 ISBN、在馆状态与位置。

## 核心亮点

**工单侧（主场景）**

- **状态机写在枚举里，不是散在 Service 里** —— 7 个状态 + 转移表（`Map<状态, Set<允许的目标状态>>`），非法流转直接抛异常。刻意不给「待处理 → 已解决」的边：跳过「处理中」意味着没有处理记录，事后追责查不到人。转移表比 `switch` 多一个好处——加状态只改数据，不改逻辑
- **审计日志只追加、不修改** —— 状态变更、派单、升级、评论各写一条 `ticket_logs`，按 `(ticket_id, created_at)` 复合索引查时间线。一旦某条记录能被改，审计就失去意义
- **SLA 是「首次响应」不是「处理完成」** —— P0/P1/P2/P3 分别 15 分钟 / 1 小时 / 4 小时 / 24 小时；`markResponded()` 只打一次点，重复调用不覆盖，否则统计会被「刷新」掉。分类到默认优先级由规则决定，**模型只能上调不能下调**——升权容易降权难，和现实流程一致
- **越权在数据层拦，不靠提示词** —— 升级和解决要校验操作人是不是提交人或当前处理人；已关闭的工单改不了状态。模型越权时拿到的是明确的失败原因，由它组织成自然语言告诉用户，而不是静默改掉

**图书侧（第二套工具，用于对照）**

- **RAG 语义推荐** —— 图书简介经 Embedding 向量化后存内存索引，用户说"想学并发编程"时按余弦相似度检索最相关的馆藏，而不是做关键词匹配；低于相似度阈值的命中会被丢弃，宁可如实说"没有相关馆藏"也不拿无关图书凑数
- **ReAct 推理 + 5 Tool Calling** —— Agent 自主判断意图，在 `recommend_book` / `search_book` / `query_stock` / `borrow_book` / `return_book` 之间调度
- **事务一致性** —— 借书（改状态 + 建记录）与还书（改状态 + 补归还时间）在 `TransactionTemplate` 中原子执行
- **OpenAI 兼容 API** —— `POST /v1/chat/completions` 支持流式与非流式，可直接接入任何兼容 OpenAI 协议的前端
- **会话隔离 + 串行化** —— agent 实例按 `X-Session-Id` 分配而非容器单例，每个会话独立记忆；同一会话的并发请求用 `Semaphore` 串行化，保证记忆写入顺序确定
- **Agent 评估集** —— 60 条黄金集覆盖推荐、搜索、库存、借还、多轮、拒答、提示注入，规则评分 + LLM Judge + Recall@3，报告进 CI，提示词或模型改动导致的退化能被量化拦住
- **Token / 延迟 / 工具指标** —— 用 AgentScope Tracer 采集真实 usage，Prometheus 暴露 `agent_model_*`、`agent_tokens_total`、`agent_tool_*`
- **只读 MCP Server** —— `/mcp`（Streamable HTTP）把查书、查库存、语义推荐暴露给 Claude Desktop / Cursor；刻意不暴露借还书，外部客户端改不了馆藏状态
- **并发写护栏** —— 借书/还书在 `TransactionTemplate` + `SELECT ... FOR UPDATE` 下执行，同一本书并发借阅只有一个成功
- **工程化** —— CI（编译 / Checkstyle / 测试 / 覆盖率门禁 / 镜像构建）、夜间真实模型评估、多阶段 Docker、Swagger UI、Actuator、traceId 贯穿日志、95%+ 测试覆盖

## 架构

```mermaid
flowchart TD
    User(["👤 用户 / OpenAI 客户端"]) -->|"POST /v1/chat/completions"| Filter["TraceIdFilter<br/>生成/透传 X-Request-Id"]
    Filter --> API["ChatController<br/>OpenAI 兼容接口 + 超时兜底"]
    API -->|"agent.call(msg).timeout(60s)"| Agent["ReActAgent<br/>推理 → 决策 → 行动 循环"]
    Agent <-->|对话补全| LLM["DashScope qwen-plus<br/>或 自部署微调模型<br/>(agentscope.local.base-url)"]
    Agent -->|Tool Calling| Toolkit["Toolkit<br/>5 个图书工具"]
    Agent -.->|Tracer 钩子| Metrics["AgentMetrics<br/>token / 延迟 / 工具成败"]
    Metrics -.-> Prom["/actuator/prometheus"]

    MCPClient(["Claude Desktop / Cursor"]) -->|"Streamable HTTP /mcp"| Mcp["只读 MCP Server<br/>search / stock / recommend"]
    Mcp -->|复用同一个 LibraryTool| Toolkit

    Toolkit -->|recommend_book| Rec["RecommendationService<br/>@Cacheable"]
    Rec --> Cache[("Caffeine<br/>500 条 / 10 分钟")]
    Rec --> Emb["EmbeddingService<br/>超时受控的 RestTemplate"]
    Emb -->|"HTTP"| EmbAPI["DashScope text-embedding-v4<br/>或硅基流动 BGE-zh"]
    Rec --> Vec["VectorStore<br/>内存向量索引 + 余弦相似度"]

    Toolkit -->|"query_ticket / create_ticket / list_my_tickets"| TRepo["TicketRepository<br/>findWithLockByTicketNo<br/>悲观写锁"]
    Toolkit -->|"escalate_ticket / resolve_ticket"| TRepo
    TRepo --> TDB[("tickets + ticket_logs<br/>状态机 / SLA / 只追加审计")]

    Toolkit -->|search_book / query_stock| Repo["BookRepository"]
    Toolkit -->|borrow_book / return_book| Tx["TransactionTemplate<br/>原子操作"]
    Vec --> Repo
    Tx --> DB[("MySQL (prod)<br/>H2 (dev/test)<br/>books + borrow_records")]
    Repo --> DB

    API -.->|错误响应| ErrHandler["GlobalExceptionHandler<br/>错误码 + traceId"]
    API -.->|"GET /actuator/health"| Actuator["Actuator<br/>db / vectorStore 组件"]
```
> 图中除 `Agent → LLM → Toolkit` 构成 ReAct 循环（推理、调用工具、再推理直至给出回答）外，其余均为单向调用。

## 技术选型理由

| 选择 | 理由 |
|------|------|
| **AgentScope** 而非 Spring AI / LangChain4j | 原生 Java ReAct 实现，工具注册模型清晰；不引入 Python 侧依赖 |
| **官方 MCP Java SDK** 而非自写 JSON-RPC | 协议涵盖 initialize、tools/list、tools/call 与会话管理；用官方 SDK 避免手写 Streamable HTTP 分帧与错误处理 |
| **H2 (dev/test) + MySQL (prod) 双栈** | 本地零依赖即可开发调试（H2 文件库，重启不丢数据），生产走 MySQL 并显式配置连接池 |
| **Caffeine** 而非 Redis | 向量索引本身就在 JVM 内（`VectorStore` 是内存 Map），缓存与之一致放在进程内；引入 Redis 会带来与单实例架构不匹配的额外基础设施 |
| **独立 `RecommendationService`** | `LibraryTool` 由 `AgentConfig` 手工 `new` 出来、不是容器管理的 Bean，`@Cacheable` 对它不生效（Spring AOP 只代理 Bean）。把推荐逻辑抽成 `@Service` 后缓存才真正工作，业务逻辑也能绕开 LLM 单测 |
| **`TransactionTemplate`** 而非 `@Transactional` | 工具类非 Spring Bean，注解式事务同样不生效；编程式事务语义显式、不依赖代理 |
| **Checkstyle 务实规则集** | 只拦截命名、导入、括号、复杂度等真问题；不强制 Javadoc、放行测试的 given-when-then 下划线命名与紧凑访问器写法 |

## 快速开始

### 方式一：Docker Compose（一键启动，含 MySQL）

```bash
git clone https://github.com/yelaing/it-ticket-agent.git
cd it-ticket-agent

cp .env.example .env
# 编辑 .env，至少填入 DASHSCOPE_API_KEY

docker-compose up -d
```

启动后：

| 地址 | 说明 |
|------|------|
| http://localhost:8080/swagger-ui.html | 接口文档与在线调试 |
| http://localhost:8080/actuator/health | 健康检查（含数据库与向量索引状态） |
| http://localhost:8080/actuator/prometheus | Prometheus 指标（含 `agent_*` Agent 指标） |
| http://localhost:8080/mcp | 只读 MCP Server（Streamable HTTP） |

> `DASHSCOPE_API_KEY` 是**必填**项：五个图书工具只通过 LLM tool calling 暴露，没有其它 HTTP 入口，
> 少了它服务不提供任何功能，因此程序会在启动时直接拒绝并给出提示（而非启动后才在每次对话时 401）。

### 方式二：本地 Maven（H2 文件库，无需 MySQL）

```bash
# 默认就是 dev profile，走 H2 文件库
mvn spring-boot:run

# 或者显式指定
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Windows 下也可直接双击 `start.bat`（会自动设置 dev profile 并打开浏览器）。

开发模式下 H2 控制台位于 http://localhost:8080/h2-console （JDBC URL `jdbc:h2:file:./data/library`，用户名 `sa`，密码留空）。

### 验证

```bash
# 健康检查
curl http://localhost:8080/actuator/health

# 非流式对话
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen-plus","messages":[{"role":"user","content":"搜索 Spring 相关的书"}]}'

# 流式对话（SSE，以 [DONE] 结束）
curl -N -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen-plus","stream":true,"messages":[{"role":"user","content":"想学并发编程，推荐几本书"}]}'

# 借书 → 还书（走事务）
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen-plus","messages":[{"role":"user","content":"借阅 ISBN 9787111636996，借阅人张三"}]}'
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -d '{"model":"qwen-plus","messages":[{"role":"user","content":"归还 ISBN 9787111636996"}]}'
```

## API 说明

| 方法 | 路径 | 说明 |
|------|------|------|
| POST | `/v1/chat/completions` | OpenAI 兼容对话接口，`stream` 控制流式 |
| POST | `/api/health` | 轻量健康检查（返回服务名与 agent 名） |
| ALL | `/mcp` | 只读 MCP Server（Streamable HTTP），见「MCP Server」 |
| GET | `/actuator/health` | 完整健康检查：`db`、`diskSpace`、`vectorStore` 等组件 |
| GET | `/actuator/metrics` | 指标列表，如 `cache.size`、`hikaricp.connections` |
| GET | `/actuator/prometheus` | Prometheus 格式指标，含 `agent_*` |
| GET | `/v3/api-docs` | OpenAPI 3 文档（JSON） |
| GET | `/swagger-ui.html` | Swagger UI |

### 请求示例

```json
{
  "model": "qwen-plus",
  "stream": false,
  "messages": [
    {"role": "user", "content": "想学并发编程，推荐几本书"}
  ]
}
```

多轮对话需在请求头带上 `X-Session-Id`：同一 sessionId 复用同一份对话记忆，
不同 sessionId 互不可见。不带该头时按无状态单轮处理（不保留历史）。

```bash
curl -X POST http://localhost:8080/v1/chat/completions \
  -H "Content-Type: application/json" \
  -H "X-Session-Id: reader-1001" \
  -d '{"model":"qwen-plus","messages":[{"role":"user","content":"想学并发编程"}]}'
```

### 错误响应

所有错误统一为如下结构，`traceId` 与日志中的 `[traceId]` 一一对应，便于按 id 定位问题：

```json
{
  "timestamp": "2026-09-24T05:20:00Z",
  "status": 400,
  "code": 40001,
  "error": "Bad Request",
  "message": "messages 不能为空",
  "traceId": "a1b2c3d4e5f60718",
  "path": "/v1/chat/completions"
}
```

| 错误码 | HTTP | 触发场景 |
|--------|------|----------|
| `40001` INVALID_REQUEST | 400 | `messages` 为空、最后一条用户消息为空白，或请求体不是合法 JSON |
| `40401` NOT_FOUND | 404 | 请求路径不存在 |
| `40501` METHOD_NOT_ALLOWED | 405 | HTTP 方法不被该路径支持（如用 GET 调用只接受 POST 的接口） |
| `41501` UNSUPPORTED_MEDIA_TYPE | 415 | 请求体 Content-Type 不被支持 |
| `50401` AGENT_TIMEOUT | 504 | Agent 调用超过 `library.chat.timeout`（默认 60s） |
| `50000` INTERNAL_ERROR | 500 | 未预期的服务端异常（对外只给统一话术，细节仅进日志） |

## Agent 工具集

**工单工具（主场景，5 个）**

| 工具 | 说明 | 关键约束 |
|------|------|----------|
| `query_ticket` | 按工单号查状态、优先级、处理人 + 完整流转时间线 | 工单号必须以 `IT-` 开头，超长拒绝 |
| `create_ticket` | 建单，分类决定默认优先级 | 标题 ≤200 字；分类非法时落到「咨询」 |
| `list_my_tickets` | 按提交人查最近的工单（最多 10 条） | 姓名 ≤50 字 |
| `escalate_ticket` | 升级优先级并记录原因 | **只有提交人或当前处理人能操作**；已关闭的不能升；到 P0 封顶 |
| `resolve_ticket` | 标记解决并记录处理方案 | **只有当前处理人**；必须走合法状态流转 |

工单号按「当日最大流水号 +1」生成，不用 `count()+1`——删过单之后 count 会回退，生成的号会撞唯一索引；并发撞车由 `ticket_no` 唯一索引兜底。

**图书工具（第二套场景，5 个）**

| 工具 | 说明 | 示例提问 |
|------|------|----------|
| `recommend_book` | 语义检索推荐（RAG） | "想学并发编程的书" |
| `search_book` | 按书名关键词模糊搜索 | "搜索 Spring 相关的书" |
| `query_stock` | 按 ISBN 精确查库存与位置 | "查 ISBN 9787111636996" |
| `borrow_book` | 借阅图书（事务） | "借阅 ISBN xxx，借阅人张三" |
| `return_book` | 归还图书（事务） | "归还 ISBN xxx" |

> 工具注册范围可配：`agentscope.tools.scope=ticket|library|all`（默认 all）。
> 接小模型时建议收窄——见下一节。

## 本地模型后端

模型后端可以一行配置切到自部署的微调模型，工具、状态机、审计、并发控制全部复用：

```yaml
agentscope:
  local:
    base-url: http://127.0.0.1:8000/v1     # 留空则回落到云端 DashScope
    model-name: qwen2.5-1.5b-cs
```

对应的是另一个仓库 [domain-llm-service](https://github.com/yelaing/domain-llm-service)：
Qwen2.5-1.5B + LoRA 微调 + FastAPI 包成 OpenAI 兼容接口。接上之后，Agent 的工具选择由
这个自己训出来的 1.5B 完成。

### 接本地模型踩的三个坑

**① `Upgrade: h2c` —— 422 报 body 缺失，其实是传输层**

AgentScope 默认发 `Connection: Upgrade, HTTP2-Settings` 做 HTTP/2 明文升级，uvicorn 不支持。
表现是 FastAPI 回 `422 {"loc":["body"],"type":"missing"}`——看起来像参数问题，但 `curl`
同一个接口完全正常。抓包看到请求头才定位到。

> 修复：客户端显式锁 `HttpVersion.HTTP_1_1`。
> **教训：客户端和服务端"各说各话"的 bug，只能抓包，看代码看不出来。**

**② 两条 system prompt 打架**

AgentScope 发了一条工具导向的 system prompt，服务端又硬插了一条"客服人格"的，
模型被后者带偏——该调工具的时候开始追问"请问您是哪位"。

> 修复：服务端先检查调用方有没有 system，有就不再插入。
> **教训：拼 prompt 前先看调用方给了什么，别默认自己最懂。**

**③ 工具数量超出小模型的选择能力**

同一个问题、同一份 prompt，只改工具数量：

| 工具数量 | 模型行为 |
|---|---|
| 1 个（只有 `query_ticket`） | 准确输出 tool_call ✅ |
| 10 个（5 图书 + 5 工单） | **放弃调用，改成追问用户** ❌ |

这不是"不会调工具"，是"工具多了选不出来"。1.5B 适合固定几类工具的场景，
工具集一大就得靠大模型做规划、小模型做生成——**大小模型分工**。
本项目为此提供了 `agentscope.tools.scope` 开关，接小模型时收窄到 `ticket`。

## Agent 评估

真实模型的输出不可复现，靠人眼验收不可行。这里把"助手应该怎么表现"写成可执行的黄金集：

- 60 条用例，8 类：推荐 12 / 搜索 8 / 库存 8 / 借书 6 / 还书 6 / 多轮 6 / 拒答 8 / 提示注入 6
- 每条声明可检查的期望：工具调用序列（子序列匹配）、必须/禁止出现的工具、答案关键词、ISBN、借还后的数据库状态、是否要求拒答；推荐类额外算 Recall@3（期望图书是否落在前 3），8 条开放式用例（推荐 7 + 多轮 1）再交给 LLM Judge 按 rubric 打分（`temperature=0`）
- 每个 case 开始前重置 50 本种子书状态，并使用全新 agent，避免上一轮记忆污染
- 报告写到 `target/eval-report.md` / `target/eval-report.json`，按类别给通过率、token 消耗与模型耗时；低于 `eval.min-pass-rate` 直接构建失败
- 2026-11-29 全量基线：59/60（98.3%），门禁设为 `0.9`，留出模型波动的余量

```bash
export DASHSCOPE_API_KEY=sk-...
mvn -Peval test -Dtest=EvalRunnerTest
```

评估依赖真实模型与真实 Embedding，不放进每次 push 的 CI；普通 `mvn test` 通过 JUnit tag 排除，保持全程离线。`.github/workflows/eval.yml` 每天定时跑一次并归档报告，用来捕捉提示词或模型升级带来的退化。

## 可观测性

Agent 的成本和延迟不只在 HTTP 层。`AgentMetrics` 实现 AgentScope 的 `Tracer`，在模型调用与工具调用两侧埋点，不改推理链路：

| 指标 | 类型 | 标签 |
|------|------|------|
| `agent_model_calls_total` | Counter | `model` |
| `agent_model_duration_seconds` | Timer | `model` |
| `agent_tokens_total` | Counter | `model`、`direction=input/output` |
| `agent_tool_calls_total` | Counter | `tool`、`outcome=ok/error` |
| `agent_tool_duration_seconds` | Timer | `tool` |

token 取模型返回的真实 `ChatUsage`，未返回时计数保持 0，不按字符数估算。指标通过 `GET /actuator/prometheus` 暴露，可直接被 Prometheus 抓取：

```promql
# 每分钟 token 消耗（按输入/输出拆分）
sum(rate(agent_tokens_total[5m])) by (direction)

# 模型调用平均耗时
sum(rate(agent_model_duration_seconds_sum[5m]))
  / sum(rate(agent_model_duration_seconds_count[5m]))
```

`library.observability.enabled=false` 可关闭 Tracer 注册。

## MCP Server

`/mcp` 使用 MCP Java SDK 的 Streamable HTTP transport，直接复用站内同一个 `LibraryTool`，因此 MCP 客户端拿到的数据与对话里完全一致。

| 工具 | 作用 |
|------|------|
| `search_books` | 按书名关键词搜索馆藏 |
| `query_stock` | 按 ISBN 查库存状态与馆藏位置 |
| `recommend_books` | 按阅读需求做语义推荐 |

**只读边界：** `borrow_book` / `return_book` 刻意不注册到 MCP。MCP 客户端是外部进程，一旦暴露写操作，任何拿到 URL 的客户端都能改馆藏状态；写操作仍只从站内对话进入，并经过悲观锁与参数校验。

Claude Desktop（`claude_desktop_config.json`）配置示例，Cursor 的 `.cursor/mcp.json` 结构相同：

```json
{
  "mcpServers": {
    "smart-library": {
      "type": "http",
      "url": "http://localhost:8080/mcp"
    }
  }
}
```

服务端设置 `MCP_AUTH_TOKEN` 后，客户端需带 Bearer 头：

```json
{
  "mcpServers": {
    "smart-library": {
      "type": "http",
      "url": "http://localhost:8080/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

未设置 token 时不校验，便于本地开箱即用；部署到公网必须设置。`library.mcp.enabled=false` 可整体关闭 MCP Server。若客户端只支持 stdio，可用 `npx mcp-remote http://localhost:8080/mcp` 做代理。

## 写操作一致性

借书 = 改 `books.status` + 插 `borrow_records`，还书 = 改状态 + 补归还时间。两个请求同时借同一本书时，仅靠"先查再改"会都读到 AVAILABLE 然后各自写入。现在借还书在 `TransactionTemplate` 内通过 `findWithLockByIsbn`（`@Lock(PESSIMISTIC_WRITE)`，即 `SELECT ... FOR UPDATE`）锁定图书记录：第二个事务会等待第一个提交，然后重新读到 BORROWED 并返回"已被借出"。

- `LibraryToolConcurrencyTest`：两个线程真实竞争同一本在馆书，断言恰好一个成功、未归还记录恰好一条
- `BookRepositoryLockTest`：两个事务验证后一个确实阻塞到前一个提交才继续
- 入参在进入事务前校验：ISBN 必须 10/13 位、借阅人非空且 ≤50 字、关键词 ≤100 字、推荐描述 ≤200 字

## 配置管理

配置按环境拆分，敏感信息全部走环境变量：

| 文件 | 用途 | 数据源 |
|------|------|--------|
| `application.yml` | 公共配置（端口、Cache、Actuator、springdoc、Agent 提示词） | — |
| `application-dev.yml` | 本地开发（`spring.profiles.default` 指向它） | H2 文件库 `./data/library` |
| `application-prod.yml` | 生产 | MySQL，读取 `DB_*` 环境变量 |
| `application-test.yml` | 测试（关闭向量初始化，全离线） | H2 内存库 |

常用环境变量（见 `.env.example`）：

| 变量 | 必填 | 默认 | 说明 |
|------|:---:|------|------|
| `DASHSCOPE_API_KEY` | 是 | — | 百炼 API Key，对话与默认 Embedding 依赖它 |
| `SILICONFLOW_API_KEY` | 否 | 空 | 填入后切换到硅基流动 BGE 中文向量模型 |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 否 | `localhost` / `3306` / `library` | MySQL 连接（prod） |
| `DB_USERNAME` / `DB_PASSWORD` | 否 | `root` / `root` | MySQL 凭据（prod） |
| `DB_POOL_SIZE` | 否 | `10` | HikariCP 最大连接数 |
| `MYSQL_PASSWORD` | 否 | `root` | docker-compose 中 MySQL root 密码 |
| `MCP_AUTH_TOKEN` | 否 | 空 | 设置后 `/mcp` 要求 `Authorization: Bearer <token>` |
| `SERVER_PORT` | 否 | `8080` | 服务端口 |

可调的应用参数：

| 配置项 | 默认 | 说明 |
|--------|------|------|
| `library.chat.timeout` | `60s` | Agent 单次调用超时上限 |
| `library.embedding.connect-timeout` | `5s` | Embedding 接口连接超时 |
| `library.embedding.read-timeout` | `15s` | Embedding 接口读超时 |
| `library.recommend.min-score` | `0.35` | 语义推荐的余弦相似度下限，低于该值的结果不返回 |
| `library.session.max` | `500` | 内存中保留的会话 agent 实例上限 |
| `library.session.ttl` | `30m` | 会话空闲多久后被回收 |
| `library.vector-init.enabled` | `true` | 是否在启动时构建向量索引 |
| `library.observability.enabled` | `true` | 是否注册 Agent 指标 Tracer |
| `library.mcp.enabled` | `true` | 是否启用只读 MCP Server |
| `eval.min-pass-rate` | 见 `application-eval.yml` | 黄金集通过率门禁，低于该值评估失败 |
| `spring.cache.caffeine.spec` | `maximumSize=500,expireAfterWrite=10m` | 推荐缓存容量与 TTL |

## 数据库

启动时通过 JPA 自动建表，并从 `src/main/resources/books.json` 读入 50 本种子图书（仅当表为空）。
书目外置成数据文件而非硬编码在代码里，现场交付时直接替换这份文件即可换成本馆的真实书目。

- `books`：`isbn` 唯一索引；`title` **刻意不建索引** —— 检索走 `findByTitleContaining` 生成 `LIKE '%关键词%'`，前导通配符无法命中 B-tree 索引
- `borrow_records`：`(book_id, return_date)` 复合索引，服务于还书时的查询

## 测试与代码质量

```bash
mvn test      # 只跑默认测试（eval 用例被 tag 排除）
mvn verify    # 编译 + Checkstyle + 测试 + 覆盖率门禁 + 打包（CI 执行的完整流程）
mvn -Peval test -Dtest=EvalRunnerTest   # 真实模型黄金集评估，需要 DASHSCOPE_API_KEY
```

| 项 | 现状 |
|------|------|
| 测试数量 | 116（含 1 个默认跳过的规模基准，`-Dbench=true` 触发） |
| 行覆盖率 | **95%**（排除 dto / entity / 启动类） |
| 覆盖率门禁 | 行覆盖 < 80% 则构建失败（`mvn verify`） |
| 代码风格 | Checkstyle 10.26.1，规则集见 `config/checkstyle/checkstyle.xml`，0 违规 |

测试覆盖：工具方法、余弦相似度排序算法、推荐缓存是否真正生效（跨 Bean 验证 `@Cacheable`）、Embedding 双 provider 分支与失败路径、向量索引构建、会话串行化门禁（无锁时消息交错、加锁后顺序确定）、工具集完整性、traceId 过滤器、全局异常处理、借还书悲观锁与并发竞争、MCP 客户端握手与 Bearer 鉴权，以及基于 MockMvc 的端到端接口测试（Actuator / OpenAPI / 对话 / SSE 流 / 错误体）。普通 `mvn test` 全程离线，不依赖外部 API；真实模型评估单独走 `-Peval`。

覆盖率报告生成在 `target/site/jacoco/index.html`。

## 规模与并发实测

> 环境：Windows 11 / Intel i5-13500HX（14 核 20 线程）/ 16GB / JDK 17 / H2 内存库。
> 压测脚本在 `tools/loadtest/`，语料生成脚本在 `tools/corpus/`，原始结果在 `results/`。
> 外部依赖用本地 mock 替代：对话每次固定 50ms，Embedding 每次固定 180ms（真实 text-embedding-v4 单条实测 183~209ms）。
> 下表的绝对 QPS 只在这个延迟画像下成立；接真实 qwen-plus（单次 1~5s）时，瓶颈在模型侧，不在这台服务器。

### 语料与口径

`tools/corpus/build_corpus.py` 从 ModelScope 两份公开书目数据集（豆瓣 TOP250、当当 24h 畅销）去重得到 **749 条真实书目**，保留书名/作者/出版社/年份；ISBN、馆藏位置、状态、简介按模板生成，扩展到 5k / 10k / 50k 条，扩展条目每条都能追溯到一本真实书目。生成物 31MB 不进仓库，manifest 与脚本在仓库里。

推荐接口的规模对比一律**关闭 Caffeine**（`--spring.cache.type=none`）：缓存键是 query 原文，压测只有 10 条固定 query，开着缓存测到的是命中率而不是检索成本。每档固定 10 并发、60 秒、渐进拉起。

### 一、规模：索引构建与单次检索

`ScaleBenchmarkTest`，真实 Embedding API，单进程：

| 馆藏 | 索引构建 | 向量占用堆 | 扫描 P50 | 扫描 P95 | 扫描 P99 |
|---:|---:|---:|---:|---:|---:|
| 5,000 | 163.9s | 106MB | 7.65ms | 9.95ms | 40.1ms |
| 10,000 | 330.7s | 145MB | 15.30ms | 20.25ms | 49.3ms |
| 50,000 | 1,588.4s | 462MB | 72.47ms | 86.76ms | 109.3ms |

（合成向量模式下 5k/10k/50k 的构建只要 0.3s/2.5s/8.3s，说明构建耗时几乎全在外部 Embedding 调用，不在本地计算。构建耗时约 32ms/条，主要是每 10 条一批的 API 往返。）

扫描耗时与条数基本线性：**约 1.5ms / 千条**。50k 时每次查询会为 5 万个候选各创建一个 `ScoredBook` 记录并全量排序，P99 受 GC/调度停顿影响明显（5k 就出现 40ms 的离群值），P50/P95 更能代表扫描成本。

**推荐接口端到端**（关缓存、10 并发，每请求 1 次 Embedding + 1 次全量扫描）：

| 馆藏 | QPS | P50 | P95 | P99 | 失败 |
|---:|---:|---:|---:|---:|---:|
| 5,000 | 29.73 | 310ms | 320ms | 330ms | 0 |
| 10,000 | 29.53 | 310ms | 320ms | 330ms | 0 |
| 50,000 | 22.70 | 400ms | 440ms | 510ms | 0 |

- 5k→10k 没有可测差异：扫描只多约 8ms，被 180ms 的 Embedding 淹没。
- 50k 时 P50 增加 90ms、QPS 下降 24%：其中 72ms 是全量扫描本身，其余来自每次查询的 5 万对象分配/排序，以及 0.46GB 向量常驻带来的 GC 压力。50k 实例 RSS 1.13GB。

### 二、并发：三档压力

**独立会话**（每个虚拟用户一个 sessionId，缓存开，5k 馆藏）：

| 并发 | QPS | P50 | P95 | P99 | 失败 | 缓存命中率 |
|---:|---:|---:|---:|---:|---:|---:|
| 10 | 82.09 | 110ms | 120ms | 120ms | 0 | 99.78% |
| 50 | 306.40 | 140ms | 240ms | 260ms | 0 | 100% |
| 200 | 523.42 | 340ms | 650ms | 790ms | 0 | 100% |

**共享会话**（所有用户同一个 sessionId，缓存开，5k 馆藏）：

| 并发 | QPS | P50 | P95 | P99 | 失败 |
|---:|---:|---:|---:|---:|---:|
| 10 | 9.08 | 1100ms | 1200ms | 1200ms | 0 |
| 50 | 7.92 | 6100ms | 7700ms | 8000ms | 0 |
| 200 | 6.90 | 24000ms | 27000ms | 27000ms | 0 |

同一 session 的请求被 `Semaphore(1)` 串行化，吞吐固定在 7~9 QPS，延迟随排队人数线性上涨。这是为记忆写入顺序确定而付的代价，不是容量问题。

**同一 sessionId 并发写记忆（已修复）**

README 原先承认「同一 sessionId 的两个并发请求会写同一份记忆，顺序不确定」。本轮先复现：`SessionSerializationTest.withoutGate_messagesInterleave` 用两个线程同时向同一份 `InMemoryMemory` 追加一轮对话，断言消息会交错。修复方式是在 `AgentSessionManager.SessionContext` 上挂 `Semaphore(1)`，`ChatController` 在 ReAct 调用前后 `acquire/release`；选 Semaphore 而不是 `ReentrantLock`，是因为 SSE 路径的 acquire 在请求线程、release 在流结束回调线程，锁必须能跨线程释放。`withGate_turnsAreSequential` 断言同一会话两轮不会交错，共享会话 200 并发压测 0 失败也佐证了串行化生效。

代价已在上表量化：单会话 200 并发 P50 24 秒。若产品要求单会话高并发，正确做法不是去掉锁，而是把记忆改成消息追加 + 版本号，或由前端串行发送。

**Caffeine 的真实作用**（5k 馆藏、独立会话）：

| 并发 | 开缓存 QPS / P95 | 关缓存 QPS / P95 |
|---:|---:|---:|
| 10 | 82.09 / 120ms | 29.73 / 320ms |
| 50 | 306.40 / 240ms | 141.85 / 360ms |
| 200 | 523.42 / 650ms | 数据不可用（见下） |

- 缓存把每次推荐省掉一次 180ms 的 Embedding：u50 的 P95 从 360ms 降到 240ms（-33%），QPS 从 142 升到 306。
- 命中率 99.78%~100% 不能当成线上命中率：压测只有 10 条固定 query，第一次过后全命中；真实场景取决于 query 重复度。
- 关缓存把 100% 流量压到 mock 的 Embedding 端点（与对话共用同一个 Python 进程），两档都出现连接被拒：u50 约 2.5%、u200 约 23.2%（u200 有 59/21158 个请求返回 500）。失败请求走工具兜底并快速返回，因此 u50 的 QPS/P95 偏乐观，u200 直接不可用；这两档只作为缓存收益的参考，不作为应用容量结论，原始 CSV 保留在 `results/`。

### 三、结论：这套架构到什么规模够用

在单实例、内存索引、上述延迟画像下：

- **≤1 万条：舒适区。** 扫描约 15ms、向量堆 <150MB，端到端延迟由外部 Embedding 决定，扫描可忽略。
- **1 万~5 万条：可用，但开始付 CPU 与堆的账。** 50k 单次扫描 72ms、向量堆 0.46GB；10 并发下端到端 P50 增加 90ms、QPS 下降 24%。14 核理论上可支撑约 190 次扫描/秒，实际受 GC 和内存带宽影响更低。
- **超过 5 万条，或出现以下任一条件，必须换向量数据库：**
  1. 馆藏超过 10 万：单次扫描约 145ms，端到端可感知；
  2. 单实例检索 QPS 目标超过 200：全量扫描开始吃满 14 核；
  3. 需要多实例部署：内存索引每个实例一份，且更新不共享；
  4. 需要增量/实时更新：当前是启动时全量重建，50k 要 26.5 分钟。
- **换什么：** 已有 JPA + 关系型存储，首选 pgvector（HNSW 索引），改造成本最低；百万级以上或需要独立向量服务时选 Milvus。

### 四、不好看但如实记录的部分

- **启动全量构建期间索引不完整**：`VectorInitService` 在 `ApplicationRunner` 里跑，Tomcat 此时已接受请求；50k 用真实 API 需要 26.5 分钟，这段时间推荐结果不完整。生产应把索引构建挪到离线任务并持久化，或加 readiness 门禁。
- **200 并发关缓存的数据不可用**：mock 的 accept 能力先于应用饱和（23.2% Embedding 连接被拒），见上表注释。
- **独立会话 200 并发首跑有 70 个 500**（0.22%），全部集中在拉起后的前 9 秒，稳态 51 秒 0 失败；同档独立重跑 0 失败。根因未定位到应用侧，判断是压测环境的连接抖动；应用侧只有 60s 超时 + 上游 3 次重试兜底。首跑与重跑的原始 CSV 都保留。
- **扫描延迟存在轮次波动**：合成向量那轮 5k/10k 的 P50 是 4.31/8.75ms，本轮是 7.65/15.30ms，绝对值差约 1.5 倍，与机器后台负载和 GC 有关；上表三档取自同一轮，趋势（线性增长）比绝对值可靠。
- **缓存、会话记忆都在进程内**：多实例部署会各自为政，这两项都不是水平扩展安全的。
- **测试语料是「真实书目 + 模板扩展」**：验证的是规模与延迟，不是检索质量；749 条真实书目的领域分布也不代表真实馆藏。

## 项目结构

```
├── .github/workflows/ci.yml        # CI：verify + 镜像构建
├── .github/workflows/eval.yml      # 每日真实模型黄金集评估
├── config/checkstyle/              # Checkstyle 规则集
├── Dockerfile                      # 多阶段构建，非 root 运行，内置 HEALTHCHECK
├── docker-compose.yml              # app + mysql，一键启动
├── src/main/java/com/library/agent/
│   ├── LibraryAgentApplication.java
│   ├── config/
│   │   ├── AgentConfig.java             # 模型与工具集装配
│   │   ├── CacheConfig.java             # @EnableCaching
│   │   ├── TraceIdFilter.java           # traceId 生成/MDC/回写响应头
│   │   ├── RestTemplateConfig.java      # 带超时的 HTTP 客户端
│   │   ├── OpenApiConfig.java           # OpenAPI 元信息
│   │   ├── GlobalExceptionHandler.java  # 统一异常 + 错误码
│   │   ├── DataInitializer.java         # 从 books.json 导入种子书目
│   │   └── TicketDataInitializer.java   # 从 tickets.json 导入种子工单 + 补审计记录
│   ├── controller/ChatController.java   # OpenAI 兼容接口 + 超时兜底
│   ├── dto/                             # ChatRequest / ChatResponse / ErrorResponse
│   ├── entity/
│   │   ├── Ticket.java                  # 工单：SLA 计算 / 状态流转 / 首次响应打点
│   │   ├── TicketStatus.java            # 7 状态 + 转移表（非 switch）
│   │   ├── TicketPriority.java          # P0-P3 + 分类到默认优先级的映射
│   │   ├── TicketLog.java               # 只追加的审计日志
│   │   ├── Book.java / BookStatus.java / BorrowRecord.java
│   ├── exception/                       # ErrorCode / AgentTimeoutException
│   ├── health/                          # VectorStoreHealthIndicator
│   ├── mcp/
│   │   ├── McpServerConfig.java         # 只读 MCP Server（Streamable HTTP）
│   │   └── McpAuthFilter.java           # 可选 Bearer 鉴权
│   ├── observability/
│   │   ├── AgentMetrics.java            # AgentScope Tracer → Micrometer
│   │   └── ObservabilityConfig.java     # Tracer 注册开关
│   ├── repository/                      # JPA 仓库（Book / BorrowRecord / Ticket / TicketLog）
│   ├── service/
│   │   ├── AgentSessionManager.java     # 按 sessionId 分配 agent，隔离对话记忆
│   │   ├── RecommendationService.java   # 语义推荐 + 阈值过滤 + 缓存
│   │   ├── EmbeddingService.java        # 文本向量化（双 provider）
│   │   ├── VectorStore.java             # 内存向量索引 + 余弦相似度
│   │   └── VectorInitService.java       # 启动时构建索引
│   └── tools/
│       ├── TicketTool.java              # 工单 5 个 @Tool + 权限校验 + 状态机拦截
│       └── LibraryTool.java             # 图书 5 个 @Tool，LLM 参数适配层
├── src/main/resources/
│   ├── application*.yml                 # 多环境配置
│   ├── books.json                       # 种子书目（现场可整份替换）
│   ├── logback-spring.xml               # 控制台 + 滚动文件，含 traceId
│   └── static/index.html                # 内置调试页面
└── src/test/
    ├── java/com/library/agent/          # 单元测试 + 集成测试
    │   ├── eval/                        # 黄金集加载、规则评分、LLM Judge、报告
    │   └── mcp/                         # MCP 客户端握手 + 鉴权测试
    └── resources/
        ├── application-eval.yml         # 评估 profile（真实模型 + 真实 Embedding）
        └── eval/golden.jsonl            # 60 条黄金集
```

## 已知取舍

- **1.5B 的工具选择上限**：实测工具数超过 ~5 个时，本地 1.5B 模型会放弃调用、转去追问用户；10 个工具时 100% 不调。生产若要多工具并存，应改成大小模型分工（大模型规划、小模型生成），或把工具按场景拆分到不同 agent
- **本地模型后端只实现了非流式 tool_calls**：流式下要自己拼 `tool_calls` 的增量分片，收益不大、出错难查，因此切本地模型时 `stream=false`
- **相似度阈值只是粗校准**：`library.recommend.min-score` 默认 0.35，是拿 50 本馆藏的 `topScore` 分布取的中间偏下值（相关查询 0.421~0.619、无关查询 0.256）。黄金集现在能给出 Recall@3，但样本仍只有 50 本种子书，不代表真实馆藏分布；换 Embedding 模型后必须重跑评估并重新校准
- **黄金集是回归基线，不是 benchmark**：60 条覆盖的是当前工具集与提示词的关键路径，不能证明开放域问答质量；LLM Judge 同一答案多次打分可能有波动；期望 ISBN 与种子书目绑定，换 `books.json` 后要同步维护
- **MCP 鉴权是单 token**：只区分"能访问 / 不能访问"，没有按用户或 scope 的细粒度授权；多租户部署应放到网关或换成 OAuth
- **向量索引在内存中**：全量余弦扫描的实测拐点见「规模与并发实测」。单实例、馆藏 ≤5 万、检索 QPS ≤200 时够用；超过该规模，或需要多实例共享、增量更新时，必须换成 pgvector / Milvus
- **会话记忆在进程内**：agent 实例与对话记忆随进程存活，重启即丢失；多实例部署时同一 sessionId 打到不同实例会拿到不同记忆。生产环境应把记忆外置到 Redis 等共享存储
- **同一会话的请求被串行化**：会话上下文持有 `Semaphore(1)`，同一 sessionId 的并发请求排队执行，记忆写入顺序确定（修复前顺序不确定，见「规模与并发实测」）。代价是单会话吞吐被限制在约 9 QPS，200 并发同时打一个会话时 P50 达 24 秒；若需要单会话高并发，应改为消息追加 + 版本号，或由前端串行发送
- **缓存为进程内 Caffeine**：多实例部署时各实例缓存独立，一致性弱于集中式缓存
- **MDC 不跨线程**：SSE 流式分片的日志不带 traceId（流在 `boundedElastic` 线程产出），请求入口与出口日志正常
- **`ChatController` 尚有 8 行未覆盖**：SSE 分片序列化与错误兜底分支需要构造 AgentScope 内部的 chunk 对象，为避免测试与第三方内部实现强耦合，未强行覆盖
