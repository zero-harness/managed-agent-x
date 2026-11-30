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

## 从 endpoint 运行第一轮（以美团 CatPaw 为例）

在同一账号准备一个已有 Agent 和 Environment。用密钥管理器向当前进程注入
`MA_API_KEY`，将资源 ID 放入 `MA_AGENT_ID` 和 `MA_ENVIRONMENT_ID`。
从仓库根目录运行：

```sh
export MA_ENDPOINT=https://api.catpaw.meituan.com/v1
mvn -q install
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.EndpointDemo \
  -Dexec.args='"用一句话介绍你的能力"'
```

<a href="src/main/java/io/zeroharness/managedagents/examples/EndpointDemo.java" target="_blank" rel="noopener noreferrer">完整调用示例</a>
读取 endpoint 和凭据，创建 Session，发送一次消息，按本轮输入 ID 读取结果。
成功时输出 `state=COMPLETED` 和回复。超时返回 `RUNNING`，需要审批时返回
`NEEDS_ACTION`。将示例打印的会话和输入 ID 与原账号、endpoint 一起保存。
若发送响应丢失，SDK 抛出 `SubmissionUnknownException`；已知会话可查历史核对是否受理。
取得输入 ID 后，可以只恢复观察：

```sh
mvn -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.EndpointDemo \
  -Dexec.args='resume SESSION_ID INPUT_EVENT_ID'
```

应用依赖 `io.zeroharness:managed-agent-sdk:0.1.0-SNAPSHOT`，从本地 Maven 安装。
切换已适配的厂商时，替换 endpoint、该账号的凭据和资源 ID 即可。私有网关需显式选用它实际实现的协议，如
`ManagedAgents.connect(ManagedAgents.Provider.KIMI, gatewayBaseUrl, gatewayKey)`。

### 厂商差异由谁处理？

| 协议 | 适配器处理的差异 |
| --- | --- |
| Anthropic | 官方 Java SDK 处理 Beta 协议头与序列化。会话写请求标为一次性，以便按输入 ID 安全恢复。 |
| Kimi | Bearer 加版本头。历史分页、SSE 续流、输入事件各用不同 ID。 |
| 智谱 / 火山方舟 | 共享点分隔的事件类型。智谱要求两个版本头，方舟有自己的 API 路径。断流后都可补读会话历史。 |
| 美团 CatPaw | 使用 `x-api-key`，从发送回执取输入 ID，按 `next_page` 读取主线程事件。 |
| Qoder | 使用 Bearer 访问令牌。原生 SSE 续流使用 `Last-Event-ID`。 |
| 阿里云百炼 | 地址包含工作空间。输入封装在 `input`，状态来自 `session_status` 的内容块。待处理调用与审批批次保留在原生事件中。 |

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
