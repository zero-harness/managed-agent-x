# Session/Event demo

Requires JDK 17+ and Maven 3.9+. From the repository root:

```sh
mvn install
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.OfflineDemo \
  -Dexec.classpathScope=test
```

The offline demo calls the production adapters against local HTTP/SSE fixtures.
CatPaw, Anthropic and Kimi run the same `EndpointDemo.run` code, submit once and
recover `Complete result.` from paginated history. No provider account is used.
Anthropic and Kimi also run `ConversationDemo.run` with one session, two sequential submissions,
and a separate result for each input event. These synthetic responses verify
session reuse and result boundaries; they do not prove model memory.

## 一条命令切换厂商与 endpoint

在根目录执行一次 `mvn install`。先用密钥管理器注入每个账号的凭据，再为常用厂商配置各自的 endpoint 与资源。例如下面两个配置可以同时保留：

```sh
export MA_CATPAW_ENDPOINT=https://api.catpaw.meituan.com/v1
# 注入 MA_CATPAW_API_KEY、MA_CATPAW_AGENT_ID 和 MA_CATPAW_ENVIRONMENT_ID
export MA_GOOGLE_ENDPOINT=https://generativelanguage.googleapis.com/v1beta
export MA_GOOGLE_AGENT_ID=antigravity-preview-09-2026
# 注入 MA_GOOGLE_API_KEY

export MA_PROVIDER=CATPAW
mvn -q -pl examples exec:java -Dexec.args='"用一句话介绍你的能力"'

export MA_PROVIDER=GOOGLE
mvn -q -pl examples exec:java -Dexec.args='"用一句话介绍你的能力"'
```

`MA_ENDPOINT` 可以临时覆盖当前厂商的地址，`unset MA_ENDPOINT` 恢复各自的配置。显式选择厂商时，私有网关应填完整协议基地址。省略 `MA_PROVIDER` 时，SDK 根据官方 endpoint 识别协议，示例沿用 `MA_ENDPOINT`、`MA_API_KEY`、`MA_AGENT_ID`、`MA_ENVIRONMENT_ID`。

| `MA_PROVIDER` | 在 `MA_<厂商>_` 前缀下配置的值（各家均需 `ENDPOINT`） |
| --- | --- |
| `ANTHROPIC`、`KIMI`、`ZHIPU`、`BAILIAN`、`ARK`、`CATPAW`、`QODER` | `API_KEY`、已有 `AGENT_ID` 和 `ENVIRONMENT_ID`。Qoder 的凭据为访问令牌。 |
| `OPENAI` | `API_KEY` 和已保存的 `AGENT_ID`。默认创建 OpenAI 托管环境，可通过 `ENVIRONMENT_ID` 指定预热好的环境。 |
| `GOOGLE` | `API_KEY` 和 Gemini 托管 `AGENT_ID`。可选 `ENVIRONMENT_ID=remote` 请求远程环境。 |
| `MICROSOFT` | `API_KEY` 填有项目访问权限的 Microsoft Entra 访问令牌。endpoint 填含项目、Agent 名称并以 `/endpoint/protocols/openai` 结尾的 Foundry 地址。 |
| `AWS` | `AGENT_ID` 填 Harness ARN。AWS SDK 使用标准 IAM 凭据链签名，endpoint 的区域与 ARN 一致，角色需要 InvokeHarness 权限。 |

<a href="../README.md" target="_blank" rel="noopener noreferrer">十一个产品的官方 endpoint</a> · <a href="src/main/java/io/zeroharness/managedagents/examples/EndpointDemo.java" target="_blank" rel="noopener noreferrer">示例源代码</a>

示例输出厂商、会话或任务 ID、状态和文本。OpenAI、Google 和 Foundry 可用同一账号和 endpoint 执行 `resume ID` 查询已提交任务。七家 Session/Event 协议优先使用 `resume SESSION_ID INPUT_EVENT_ID`。缺少输入 ID 时，单参数恢复只适用于本示例创建的全新、独占、仅提交过一次的会话。AWS 的 `submit` 消费本次签名调用的事件流并在本地返回最终结果，应用应自行保存该结果。

```sh
mvn -q -pl examples exec:java -Dexec.args='resume SESSION_ID INPUT_EVENT_ID'
```

### 厂商差异由谁处理？

| 协议 | 适配器处理的差异 |
| --- | --- |
| Anthropic | 官方 Java SDK 处理 Beta 协议头与序列化。会话写请求标为一次性，以便按输入 ID 安全恢复。 |
| Kimi | Bearer 加版本头。历史分页、SSE 续流、输入事件各用不同 ID。 |
| 智谱 / 火山方舟 | 共享点分隔的事件类型。智谱要求两个版本头，方舟有自己的 API 路径。断流后都可补读会话历史。 |
| 美团 CatPaw | 使用 `x-api-key`，从发送回执取输入 ID，按 `next_page` 读取主线程事件。 |
| Qoder | 使用 Bearer 访问令牌。原生 SSE 续流使用 `Last-Event-ID`。 |
| 阿里云百炼 | 地址包含工作空间。输入封装在 `input`，状态来自 `session_status` 的内容块。待处理调用与审批批次保留在原生事件中。 |
| OpenAI | 创建带初始输入的 Session，按根 Turn 状态判断完成，分页读取该轮的 Items。<a href="https://developers.openai.com/api/docs/guides/agents-api/sessions/events" target="_blank" rel="noopener noreferrer">Session events</a> |
| Google | 后台创建 Interaction，按 ID 查询状态，从模型输出步骤收集文本。<a href="https://ai.google.dev/gemini-api/docs/custom-agents" target="_blank" rel="noopener noreferrer">Managed agents</a> |
| Microsoft | 使用 Agent 专属 Responses 地址和 Entra 令牌，从 Response 读取助手输出。<a href="https://learn.microsoft.com/azure/foundry/agents/quickstarts/prompt-agent" target="_blank" rel="noopener noreferrer">Prompt agent quickstart</a> |
| AWS | AWS Java SDK 调用 InvokeHarness，解析助手文本增量和最终停止原因。<a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-get-started.html" target="_blank" rel="noopener noreferrer">InvokeHarness 示例</a> |

`SessionEvents.await` 只补读原会话。同一页的暂时性传输故障或 503 等服务端错误最多尝试三次，
401、403 和 429 直接返回调用方。轮内有其他写入方时，结果归属可能无法确认。生产验证应使用目标账号实际运行两轮并模拟断网，核对输入回执、恢复后的结果和计费。

## 原有流式与多轮示例

To run against a real account, configure existing Agent and Environment IDs:

```sh
export ANTHROPIC_MANAGED_API_KEY='...'
export ANTHROPIC_MANAGED_AGENT_ID='...'
export ANTHROPIC_MANAGED_ENVIRONMENT_ID='...'
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.SessionDemo \
  -Dexec.args='anthropic "Reply with a short greeting"'
```

For Kimi, set `KIMI_MANAGED_API_KEY`, `KIMI_MANAGED_AGENT_ID` and
`KIMI_MANAGED_ENVIRONMENT_ID`, then change the first argument to `kimi`.
These dedicated credential names avoid silently using credentials for unrelated
Anthropic-compatible chat gateways.

## 同一会话连续两轮

使用上面配置的厂商凭据和资源 ID，执行：

```sh
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.ConversationDemo \
  -Dexec.args='anthropic "Remember this project code: ORCHID-42. Reply OK." "What project code did I give you?"'
```

切换 Kimi 时把第一个参数改为 `kimi`。两轮使用同一个 Session ID，
第二轮不重复发送第一轮文本，由厂商保存上下文。真实账号联调时应核对第二轮
回复包含 `ORCHID-42`；本地固定样本不具备模型推理能力，不能替代这项验收。

同一会话须由一个写入方串行提交：上一轮完成后才能提交下一轮。
遇到待操作、失败、超时或归属不明时，示例停止提交后续消息。
如果输入已受理但未返回事件 ID，示例保留并输出 Session ID，要求查历史后继续，
不会重发输入或猜测第二轮的边界。恢复旧轮次时只输出该轮的完整消息，
不会混入后续轮次；若在终态前读到另一条已处理输入，结果标记为 `UNKNOWN`。

The program prints the session and accepted input IDs before waiting. Continue
observing an existing task without submitting it again:

```sh
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.SessionDemo \
  -Dexec.args='anthropic resume SESSION_ID INPUT_EVENT_ID'
```

Resume must use the original provider/account. If a provider accepts input without
returning its ID, inspect that exclusively owned session's durable history to find
the input ID before using this resume command. `SessionEvents.await` returns a
snapshot on timeout; it does not cancel remote work, and an in-flight HTTP read
can outlast the polling deadline. `NEEDS_ACTION` is a pause, including tool
confirmation or budget exhaustion; it is not successful completion. This slice
reports blocking event IDs but does not yet submit approvals or tool results.

Live acceptance remains separate: verify account access and resource readiness,
two sequential turns sharing context, actual network loss, history retention,
and tool-action continuation. Offline fixtures cannot establish those guarantees.

## Redis Streams 跨实例接力

从仓库根目录执行 `mvn install`。为各进程配置同一个 `REDIS_URL`。worker 可以直接复用上文的 `MA_PROVIDER` 及厂商前缀配置，`MA_ENDPOINT` 可临时覆盖地址。原有 `MA_API_KEY`、`MA_AGENT_ID`、`MA_ENVIRONMENT_ID` 仍可供单一部署使用。`MA_BINDING` 填应用分配的不可变账号和部署版本别名。AWS 使用标准 IAM 凭据链。下面的 run ID 在新的独立任务中应替换为新值。

```sh
relay() { mvn -q -pl examples exec:java -Dexec.mainClass=io.zeroharness.managedagents.examples.RedisRelayDemo "-Dexec.args=$*"; }
relay start run-demo hello
relay serve run-demo 8080
# 另一终端
curl -N http://127.0.0.1:8080/events
# 原 worker 停止后，可在配置相同绑定的另一节点执行
relay recover run-demo
```

`serve` 绑定本机回环地址。浏览器重连时会携带最后收到的 SSE ID；用 curl 可设置 `Last-Event-ID` 请求其后的事件。读者不需要厂商凭据。 <a href="../managed-agent-redis/README.md" target="_blank" rel="noopener noreferrer">接管、缺口与宿主职责</a>
