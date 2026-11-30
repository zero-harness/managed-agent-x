# 托管 Agent 协议准入评审

以 Claude Managed Agents 的运行时资源为基准。下表核对公开的产品协议，更新于 2026-11-30。模型名表示配置位置或文档示例，租户可用模型以该产品的部署配置为准。

## SDK 需要统一的行为

1. **Agent 与 Environment**。Agent 引用已配置的模型、指令和工具。Environment 描述执行环境。凭据、产品 endpoint、Agent ID、Environment ID 分别绑定。
2. **Session**。平台创建并持有会话，在同一 Session 可以连续发送输入。客户端断开后，平台仍保存会话状态。一个 Session 可以承载多轮任务。
3. **Event**。应用向既有会话追加输入，由平台推进执行。可独立读取有稳定 ID 的持久事件历史，以及订阅会话级实时流。分页游标、流恢复游标、输入事件 ID 和 Session ID 各有用途。
4. **结果归属**。从对应输入后的完整事件与停止原因判断本轮完成、暂停或失败。单个文本片段、HTTP 200、会话 idle 或工具调用记录都不足以独立证明任务成功。外部函数注册、审批回填和记忆可按产品扩展。

`submit / await` 是这四条之上的便捷方法。共享 Redis 负责交付应用已经观察到的事件。适配器必须能用厂商的原始资源和历史说明每条语义。

## 逐项核对

| 托管产品 | 原生资源、模型及关键差异 | 准入结论与依据 |
| --- | --- | --- |
| Anthropic Claude Managed Agents | Agent 绑定 Claude 模型和工具，Environment 提供执行配置。Session 绑定二者；用户输入、Agent 输出与运行状态都属于 Session 事件，可查询历史和订阅 SSE。 | 基准。<a href="https://platform.claude.com/docs/en/managed-agents/sessions" target="_blank" rel="noopener noreferrer">会话</a> · <a href="https://platform.claude.com/docs/en/managed-agents/events-and-streaming" target="_blank" rel="noopener noreferrer">事件</a> |
| 智谱 Z Managed Agents | Agent 绑定 GLM 模型，复用 Environment 和 Session。发送 user.message 后按会话查询或订阅事件，新建 SSE 连接仅观察后续事件。 | 符合。<a href="https://docs.bigmodel.cn/cn/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">Agent、环境、Session 与事件流</a> |
| Kimi Hosted Agents | Agent 指定模型；Session 绑定 Agent 和环境。事件内容放在 data，事件 ID 用于去重，SSE 的 id 是恢复游标。 | 符合。<a href="https://platform.kimi.com/docs/hosted-agents/overview" target="_blank" rel="noopener noreferrer">运行资源</a> · <a href="https://platform.kimi.com/docs/hosted-agents/event-stream" target="_blank" rel="noopener noreferrer">事件与恢复</a> |
| 火山方舟 Managed Agents | Agent 绑定模型或推理接入点。Session 持有 Agent 与 Environment，支持多次交互、独立提交事件、历史和实时 SSE。 | 符合。<a href="https://docs.volcengine.com/docs/ark/start-session?lang=zh" target="_blank" rel="noopener noreferrer">启动与继续 Session</a> |
| 美团 CatPaw Managed Agents | Agent 从租户模型目录选模型。托管 API 暴露 agents、environments、sessions、会话 events 和独立 events/stream。 | 符合，范围限于妙手 Managed Agents API。<a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">官方 API 参考</a> · <a href="https://s3.meituan.net/static-prod01/com.sankuai.mcopilot.nocode.deploy/c5fbas_8c155c9/assets/api-docs-CHob6HsY.yaml" target="_blank" rel="noopener noreferrer">OpenAPI 定义</a> |
| 阿里云百炼 Managed Agents | Agent 的 model.id 指定模型。创建 Session 时指定 agent 对象与 environment_id，平台保存 Agent 快照。写入 input 消息，按 next_page 查历史，通过 events/stream 订阅 session_status。 | 符合。接入的是工作空间下的 /api/v1/agentstudio。<a href="https://help.aliyun.com/zh/model-studio/managed-agents-api-overview" target="_blank" rel="noopener noreferrer">产品 API</a> · <a href="https://help.aliyun.com/zh/model-studio/session-api/" target="_blank" rel="noopener noreferrer">会话与事件</a> |
| Qoder Cloud Agents · Managed Mode | Qoder Agent 可选择模型档位，独立于百炼的 model.id。Session 绑定 Agent 与环境，同一会话支持提交、列举、订阅事件。 | 符合，限于 /api/v1/cloud 托管协议。<a href="https://docs.qoder.cn/cloud-agents/api-overview" target="_blank" rel="noopener noreferrer">区域及模式</a> · <a href="https://docs.qoder.com/cloud-agents/quickstart" target="_blank" rel="noopener noreferrer">资源绑定</a> · <a href="https://docs.qoder.com/cloud-agents/api/sessions/events/overview" target="_blank" rel="noopener noreferrer">事件流</a> |
| OpenAI Agents API · 托管 Codex | 已保存的 Agent 选择模型，原生有托管环境、Session、输入与实时事件。持久历史按 Turn/Item 保存。断线时要用 item_id 合并历史和实时更新，再从 Session.required_actions 恢复待办。 | **候选**。原来的适配器只轮询首次 Turn/Item。要进入核心还需验证同会话第二轮、输入归属、接流补历史和待办恢复。<a href="https://developers.openai.com/api/docs/guides/agents-api/sessions/events" target="_blank" rel="noopener noreferrer">OpenAI 原生事件、Items 与恢复</a> |
| Google Gemini Managed Agents · Antigravity | 可保存 Agent，配置底层 Gemini 模型和远程环境。被审查的入口创建 Interaction，后续轮次用 previous_interaction_id 关联上一轮，原适配器轮询单个 Interaction。 | 该入口不准入。没有建立与核心 Session 事件日志等价的映射。<a href="https://ai.google.dev/gemini-api/docs/custom-agents" target="_blank" rel="noopener noreferrer">托管 Agent 与 Interaction</a> |
| Microsoft Foundry Prompt Agents | 已部署的模型、指令和工具组成 Prompt Agent。Conversation 可关联多次 Response，原适配器只创建并查询单个后台 Response。 | 该入口不准入。Response 的引用不能充当多轮 Session 引用。<a href="https://learn.microsoft.com/en-us/azure/foundry/agents/quickstarts/prompt-agent" target="_blank" rel="noopener noreferrer">Prompt Agent 与对话</a> |
| AWS Bedrock AgentCore Harness | Harness ARN 选择托管配置与模型；调用方传 runtimeSessionId，同一个 ID 可以跨调用复用。InvokeHarness 在单次调用中返回二进制事件流。 | 该入口不准入。需要原生可独立读取的会话历史与实时订阅，复用 ID 本身不足以满足。<a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/APIReference/API_InvokeHarness.html" target="_blank" rel="noopener noreferrer">InvokeHarness</a> |

升级提示：旧配置 `OPENAI`、`GOOGLE`、`MICROSOFT`、`AWS` 会在建立连接时被拒绝。已有任务应在原绑定与旧版本上完成或核对。新的 Session 使用上表已准入的七个产品之一。
