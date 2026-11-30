# Managed Agent 能力对照

以 Claude Managed Agents 为基准，按 2026-11-30 查阅的厂商公开 API 对照。表中的「客户端函数」要求能声明参数 schema、收到调用、由应用执行并回填结果。MCP 是另一条接入路径，由平台调用已注册的服务。

| 托管产品 | 客户端函数 | 原生调用方式 | 切换厂商时要处理的差异 | 官方依据 |
| --- | --- | --- | --- | --- |
| Anthropic · Claude Managed Agents | 支持（基准） | Agent 声明 `custom`。应用接收 `agent.custom_tool_use`，执行后发送 `user.custom_tool_result`。 | 内置工具和 MCP 可交给平台审批。自定义函数由应用决定是否执行。 | <a href="https://platform.claude.com/docs/en/managed-agents/tools" target="_blank" rel="noopener noreferrer">工具</a> · <a href="https://platform.claude.com/docs/en/managed-agents/permission-policies" target="_blank" rel="noopener noreferrer">权限</a> |
| 智谱 · Z Managed Agents | 支持 | 在 Agent 定义中声明自定义工具，通过会话事件返回结果。 | 断线可查持久化事件。逐段预览帧没有独立 ID，也不写入历史。 | <a href="https://docs.bigmodel.cn/cn/managed-agents/tools" target="_blank" rel="noopener noreferrer">工具</a> · <a href="https://docs.bigmodel.cn/cn/managed-agents/events" target="_blank" rel="noopener noreferrer">事件</a> |
| Kimi · Hosted Agents | 支持 | 在 Agent 的 `tools` 中声明 `custom`，用 `user.custom_tool_result` 回填。 | 断线续流要保存 SSE 游标。业务事件 ID 和历史分页字段另有用途，历史不含 `agent.delta`。 | <a href="https://platform.kimi.com/docs/hosted-agents/tools" target="_blank" rel="noopener noreferrer">工具</a> · <a href="https://platform.kimi.com/docs/hosted-agents/event-stream" target="_blank" rel="noopener noreferrer">事件流</a> |
| 阿里云 · 百炼 Managed Agents | **创建接口不支持直接声明** | 公开的 Agent 工具类型只列 `builtin_toolkit`、`mcp_toolkit`。会话事件另有 `function_call` 和 `function_call_output`。 | **子 Agent 不支持工具审批**。已有业务工具可通过自定义 MCP 接入，见下文。 | <a href="https://help.aliyun.com/zh/model-studio/agent-create" target="_blank" rel="noopener noreferrer">创建 Agent</a> · <a href="https://help.aliyun.com/zh/model-studio/event-sse-stream" target="_blank" rel="noopener noreferrer">事件</a> · <a href="https://help.aliyun.com/zh/model-studio/managed-agents-builtin-tools" target="_blank" rel="noopener noreferrer">审批</a> |
| 火山引擎 · 方舟 Managed Agents | 支持 | 在 Agent 上以 `custom` 声明工具，按调用事件回填结果。 | 主 Agent 只声明自定义工具时，内置工具仍会默认启用。要限制范围须显式关闭基础工具集。 | <a href="https://docs.volcengine.com/docs/ark/tools?lang=zh" target="_blank" rel="noopener noreferrer">工具与默认权限</a> |
| 美团 · CatPaw Managed Agents | 支持 | 声明工具及 `input_schema`，用 `custom_tool_use_id` 回填。 | 子 Agent 的调用可投递到主线程。客户端按原调用 ID 回填，由服务端路由到子线程。 | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">接口</a> · <a href="https://catpaw.meituan.com/docs#/agent/session-events" target="_blank" rel="noopener noreferrer">会话事件</a> |
| Qoder · Cloud Agents | 支持 | 会话以 `requires_action` 暂停，应用发送 `user.custom_tool_result`。 | 支持用 `Last-Event-ID` 重连。消息完成后，历史增量帧不再重放，应从完整消息恢复。 | <a href="https://docs.qoder.com/cloud-agents/tools" target="_blank" rel="noopener noreferrer">工具</a> · <a href="https://docs.qoder.com/zh/cloud-agents/api/sessions/events/overview" target="_blank" rel="noopener noreferrer">断线恢复</a> |
| OpenAI · Agents API | 支持 | 在 Agent 上声明 `function`，回填 `agent.session.input.tool_result` 须带 `turn_id` 和 `call_id`。 | 重连后从 Session 的 `required_actions` 取待办。历史中的调用记录可能已经处理。 | <a href="https://developers.openai.com/api/docs/guides/agents-api/tools/functions" target="_blank" rel="noopener noreferrer">客户端函数</a> |
| Google · Gemini Antigravity | 仅有状态模式 | 在 Interaction 声明函数，以 `previous_interaction_id` 关联后续请求并提交 `function_result`。 | **不支持无状态函数续接**。后续轮次必须再次传入与首轮相同的工具列表。 | <a href="https://aistudio.google.com/docs/antigravity-agent#function-calling" target="_blank" rel="noopener noreferrer">Antigravity 函数调用</a> |
| Microsoft · Foundry Prompt Agents | 支持 | 应用根据 `function_call` 执行函数，在后续 Response 发送带 `call_id` 的 `function_call_output`。 | 选择 Copilot harness 时须沿用同一个 Conversation，不能用 `previous_response_id` 续接。 | <a href="https://learn.microsoft.com/en-us/azure/foundry/agents/how-to/tools/function-calling" target="_blank" rel="noopener noreferrer">函数</a> · <a href="https://learn.microsoft.com/en-us/azure/foundry/agents/how-to/use-tools-skills-copilot-harness" target="_blank" rel="noopener noreferrer">Copilot harness</a> |
| AWS · Bedrock AgentCore harness | 仅主 Agent | 声明 inline function，在同一 `runtimeSessionId` 再次调用 `InvokeHarness`，提交匹配的 `toolResult`。 | **子 Agent 不继承 inline function**。按请求临时传入的函数定义，续接时须再次提供。 | <a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-tools.html" target="_blank" rel="noopener noreferrer">Harness 工具</a> |

## 托管产品、原生协议与模型绑定

收录条件是厂商负责运行 Agent 循环。含 Anthropic 在内的五个产品使用形状接近的 Agent、Environment、Session 和 Event。Kimi、百炼沿用相似生命周期，但消息封装不同。OpenAI 使用 Session/Turn/Item，Google 使用带 agent 的 Interaction，Foundry 使用 Agent 专属 Responses，AWS 使用 InvokeHarness。这四个产品通过各自的协议映射到公共文本入口。

| 产品 | 官方文档中的模型绑定示例 | 来源 |
| --- | --- | --- |
| Anthropic | Claude Agent 版本，例如 `claude-opus-5-5` | <a href="https://platform.claude.com/docs/en/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">官方文档</a> |
| 智谱 / Z.ai | Agent 的 GLM 模型，例如 `glm-5.3` | <a href="https://docs.bigmodel.cn/cn/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">官方文档</a> |
| 火山方舟 / Ark | Agent 的豆包模型或项目推理接入点，例如 `doubao-seed-2-1-pro-260628` | <a href="https://docs.volcengine.com/docs/ark/create-agent-api?lang=zh" target="_blank" rel="noopener noreferrer">官方文档</a> |
| 美团 CatPaw | 按租户 GET /v1/models 选择，内置模型示例 `LongCat-2.0` | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">官方文档</a> |
| Qoder | Agent 的模型档位，例如 `ultimate` | <a href="https://docs.qoder.com/cloud-agents/quickstart" target="_blank" rel="noopener noreferrer">官方文档</a> |
| Kimi | Agent 的 model.id，例如 `kimi-k3.1-pro` | <a href="https://platform.kimi.com/docs/hosted-agents/agents" target="_blank" rel="noopener noreferrer">官方文档</a> |
| 百炼 / Model Studio | Agent 的 model.id，例如 `qwen3.7-max` | <a href="https://help.aliyun.com/zh/model-studio/agent-create" target="_blank" rel="noopener noreferrer">官方文档</a> |
| OpenAI | 保存的 Agent 选择模型，例如 `gpt-6-sol` | <a href="https://developers.openai.com/api/docs/guides/agents-api/configuration" target="_blank" rel="noopener noreferrer">官方文档</a> |
| Google | Antigravity Agent 使用 Gemini，示例底座 `gemini-4-hydrogen` | <a href="https://aistudio.google.com/docs/antigravity-agent#model-selection" target="_blank" rel="noopener noreferrer">官方文档</a> |
| Microsoft | Prompt Agent 绑定 Foundry 模型部署，例如 `gpt-5-mini` | <a href="https://learn.microsoft.com/en-us/azure/foundry/agents/quickstarts/prompt-agent" target="_blank" rel="noopener noreferrer">官方文档</a> |
| AWS | Harness 配置指定 Bedrock 模型或推理配置，例如 `global.anthropic.claude-sonnet-5-5` | <a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-get-started.html" target="_blank" rel="noopener noreferrer">官方文档</a> |

这些值是官方示例。实际使用的模型由租户的资源版本决定；自定义网关 URL 本身无法证明远端运行了托管循环。Foundry 必须绑定已保存的 Prompt Agent，Google 传托管 Agent 标识，AWS 传 Harness ARN。

## 百炼能否复用现有业务函数？

如果应用要把本地 `lookupOrder` 的 JSON Schema 随 Agent 配置发给厂商，百炼公开的创建接口没有这个入口，会话级 `tools` 覆盖也沿用同一结构。SSE 协议定义了函数调用与回填事件，因此能解析这些事件，并不足以证明应用可以注册任意本地函数。已有订单查询服务可以封装为 MCP，在百炼注册后将服务 ID 加入 Agent 的 `mcp_servers`。 <a href="https://help.aliyun.com/zh/model-studio/session-create" target="_blank" rel="noopener noreferrer">会话覆盖</a> · <a href="https://help.aliyun.com/zh/model-studio/managed-agents-custom-mcp-skills" target="_blank" rel="noopener noreferrer">接入自定义 MCP</a>

## 三门语言共用哪些能力？

十一个产品共用提交与等待两个操作。等待方法在 Java、Python、Node.js 中分别为 `await`、`await_turn`、`awaitTurn`。统一接口尚未提供函数注册、执行回调、审批提交或结果回填。收到 `NEEDS_ACTION` 表示任务暂停，应用需要按目标厂商的原生协议处理。上表来自文档核对，工具闭环尚待真实租户验证。 <a href="../examples/README.md" target="_blank" rel="noopener noreferrer">可切换厂商的示例</a>

## 差异在哪一层处理？

| 层 | 职责 |
| --- | --- |
| 连接入口 `ManagedAgents.connect` | 按官方 endpoint 或显式指定的协议选择适配器。网关、凭据和资源 ID 由部署配置提供。 |
| 协议适配器 | 处理鉴权、请求格式、分页游标和事件解码。把预算暂停、等待工具等原生响应映射到 `Reply.state()`，保留诊断原因与可确认的待处理 ID。 |
| 公共契约 `managed-agent-core` | 统一文本输入校验、状态和只读等待策略。等待期间只重试发生暂时故障的读取。提交回执不明时交给调用方核对。 |
| 调用端 | 用 `reply.state()` 决定是否交付结果。`NEEDS_ACTION` 表示暂停，`UNKNOWN` 表示无法确认；`stopReason()` 供诊断。 |

需要进程重启后恢复的应用，可在提交前检查 `client.capabilities().contains(ManagedAgentClient.Capability.TURN_LOOKUP)`，并保存原绑定及本轮的 `sessionId`、`inputId`。十个适配器支持按 ID 查询。AWS 在 `submit` 内消费事件流，应用需保存返回的结果。七个 Session/Event 适配器还声明 `SESSION_EVENTS`。三端使用相同的能力标记，租户权限与历史保留期由厂商决定。
