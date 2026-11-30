# Managed agent capability comparison

Claude Managed Agents is the baseline. This comparison covers the public provider APIs reviewed on 2026-11-30. A client function requires a parameter schema, a call delivered to the application, and a result sent back to the agent. With MCP, the platform invokes a registered tool server.

| Managed product | Client functions | Native call and return | What changes when switching | Official docs |
| --- | --- | --- | --- | --- |
| Anthropic · Claude Managed Agents | Yes (baseline) | Declare a `custom` tool on the agent. Handle `agent.custom_tool_use` and send `user.custom_tool_result`. | Platform permission policies govern built-in and MCP tools. The application authorizes its own functions. | <a href="https://platform.claude.com/docs/en/managed-agents/tools" target="_blank" rel="noopener noreferrer">Tools</a> · <a href="https://platform.claude.com/docs/en/managed-agents/permission-policies" target="_blank" rel="noopener noreferrer">Permissions</a> |
| Z.ai · Z Managed Agents | Yes | Declare the tool on the agent and return its result as a session event. | History contains persisted events. Individual preview deltas have no event ID and cannot be retrieved from history. | <a href="https://docs.bigmodel.cn/cn/managed-agents/tools" target="_blank" rel="noopener noreferrer">Tools</a> · <a href="https://docs.bigmodel.cn/cn/managed-agents/events" target="_blank" rel="noopener noreferrer">Events</a> |
| Kimi · Hosted Agents | Yes | Declare `custom` in the agent’s `tools` and return `user.custom_tool_result`. | Reconnect with the SSE cursor. Event IDs and history pagination use separate fields. History omits `agent.delta`. | <a href="https://platform.kimi.com/docs/hosted-agents/tools" target="_blank" rel="noopener noreferrer">Tools</a> · <a href="https://platform.kimi.com/docs/hosted-agents/event-stream" target="_blank" rel="noopener noreferrer">Event stream</a> |
| Alibaba Cloud · Model Studio Managed Agents | **No direct declaration in the create API** | The public agent schema lists only `builtin_toolkit` and `mcp_toolkit`. Session events separately define `function_call` and `function_call_output`. | **Subagents do not support tool approvals.** Existing tools can be exposed through custom MCP servers, as described below. | <a href="https://help.aliyun.com/zh/model-studio/agent-create" target="_blank" rel="noopener noreferrer">Create agent</a> · <a href="https://help.aliyun.com/zh/model-studio/event-sse-stream" target="_blank" rel="noopener noreferrer">Events</a> · <a href="https://help.aliyun.com/zh/model-studio/managed-agents-builtin-tools" target="_blank" rel="noopener noreferrer">Approvals</a> |
| Volcengine · Ark Managed Agents | Yes | Declare `custom` on the agent and return the result for the call event. | Declaring only custom tools still enables the main agent’s default built-ins. Explicitly disable the base toolset to restrict access. | <a href="https://docs.volcengine.com/docs/ark/tools?lang=zh" target="_blank" rel="noopener noreferrer">Tools and defaults</a> |
| Meituan · CatPaw Managed Agents | Yes | Declare the tool and its `input_schema`. Return the result with its `custom_tool_use_id`. | A child’s call can appear on the main thread. Return the original call ID so CatPaw can route the result to the child. | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">API</a> · <a href="https://catpaw.meituan.com/docs#/agent/session-events" target="_blank" rel="noopener noreferrer">Session events</a> |
| Qoder · Cloud Agents | Yes | The session pauses with `requires_action`. Send `user.custom_tool_result` to continue. | Reconnect with `Last-Event-ID`. After a message completes, earlier delta frames are no longer replayed. Restore from the buffered message. | <a href="https://docs.qoder.com/cloud-agents/tools" target="_blank" rel="noopener noreferrer">Tools</a> · <a href="https://docs.qoder.com/zh/cloud-agents/api/sessions/events/overview" target="_blank" rel="noopener noreferrer">Reconnect</a> |

## Managed products, wire protocols and model binding

Admission requires a provider-operated agent loop, a session bound to an agent and execution environment, and native session event submission, history and streaming. <a href="protocol-review.md" target="_blank" rel="noopener noreferrer">Review of all 11 products</a>

| Product | Example from provider documentation | Source |
| --- | --- | --- |
| Anthropic | Claude agent version, e.g. `claude-opus-5-5` | <a href="https://platform.claude.com/docs/en/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">Docs</a> |
| 智谱 / Z.ai | GLM model on the agent, e.g. `glm-5.3` | <a href="https://docs.bigmodel.cn/cn/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">Docs</a> |
| 火山方舟 / Ark | Doubao model or project inference endpoint on the agent, e.g. `doubao-seed-2-1-pro-260628` | <a href="https://docs.volcengine.com/docs/ark/create-agent-api?lang=zh" target="_blank" rel="noopener noreferrer">Docs</a> |
| 美团 CatPaw | Tenant catalog from GET /v1/models, built-in example `LongCat-2.0` | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">Docs</a> |
| Qoder | Model tier on the agent, e.g. `ultimate` | <a href="https://docs.qoder.com/cloud-agents/quickstart" target="_blank" rel="noopener noreferrer">Docs</a> |
| Kimi | Agent model.id, e.g. `kimi-k3.1-pro` | <a href="https://platform.kimi.com/docs/hosted-agents/agents" target="_blank" rel="noopener noreferrer">Docs</a> |
| 百炼 / Model Studio | Agent model.id, e.g. `qwen3.7-max` | <a href="https://help.aliyun.com/zh/model-studio/agent-create" target="_blank" rel="noopener noreferrer">Docs</a> |

Model IDs and tiers are examples. The tenant’s saved agent version determines the actual binding.

## Can Bailian reuse an existing business function?

If the application needs to send a local `lookupOrder` schema when configuring an agent, Bailian’s published create API has no field for it. Session-level `tools` overrides use that same structure. The SSE protocol defines function call and result events, which alone do not establish a registration path. To expose an existing order service, publish it through MCP, register the server in Model Studio, and add its service ID to the agent’s `mcp_servers`. <a href="https://help.aliyun.com/zh/model-studio/session-create" target="_blank" rel="noopener noreferrer">Session overrides</a> · <a href="https://help.aliyun.com/zh/model-studio/managed-agents-custom-mcp-skills" target="_blank" rel="noopener noreferrer">Register a custom MCP server</a>

## What do all three SDKs support?

All seven adapters expose `submit` for one text turn in a fresh session. The wait operation is named `await` in Java, `await_turn` in Python, and `awaitTurn` in Node.js. The shared API does not yet expose function registration, callbacks, approval submission, or tool-result submission. A `NEEDS_ACTION` result signals a pause. Continuing requires the provider’s native protocol. The tool flows above were checked against documentation and await live tenant verification. <a href="../examples/README.md" target="_blank" rel="noopener noreferrer">Switchable example</a>

## Where are provider differences handled?

| Layer | Responsibility |
| --- | --- |
| Connection entry point, `ManagedAgents.connect` | Select the adapter from an official endpoint or an explicit protocol. Deployment configuration supplies the gateway, credentials and resource IDs. |
| Protocol adapter | Handle authentication, request formats, page cursors and event decoding. Map native responses such as budget pauses or tool requests to `Reply.state()`, retaining a diagnostic reason and identifiable pending IDs. |
| Shared contract, `managed-agent-core` | Own text validation, states and the read-only wait policy. Retry the individual read that failed transiently. Surface ambiguous submissions for reconciliation. |
| Caller | Use `reply.state()` to decide when to deliver a result. `NEEDS_ACTION` means paused, `UNKNOWN` means unconfirmed, and `stopReason()` is diagnostic. |

Save the original binding, session ID and input event ID to recover a turn. All seven adapters expose session events and durable lookup, subject to the provider’s permissions and retention.
