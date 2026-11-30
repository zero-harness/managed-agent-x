# 🚀 Managed Agent X · Java SDK

**简体中文** · <a href="README.en.md" target="_blank" rel="noopener noreferrer">English</a>　|　<a href="https://github.com/zero-harness/managed-agent-x" target="_blank" rel="noopener noreferrer">Java</a> · <a href="https://github.com/zero-harness/managed-agent-python" target="_blank" rel="noopener noreferrer">Python</a> · <a href="https://github.com/zero-harness/managed-agent-x-nodejs" target="_blank" rel="noopener noreferrer">Node.js</a>

> 🔥 **2027 年，你还在写 Agent Harness、调 ReAct Loop，隔壁团队的 Agent 已经提了第一个 PR。**
>
> 写出循环只要几行。难的是凌晨两点，Agent 刚建完工单，连接断了。你敢直接重试吗？

## 为什么叫 Zero Harness？

我们希望，今后做 Agent 应用，团队可以直接使用云厂商提供的 Harness。模型何时继续推理、何时调用工具、如何保存会话，都交给厂商运行。开发者只需定义任务、接入业务工具，并决定哪些操作需要审批。

**Managed Agent X 以 Anthropic 的 Claude Managed Agents SDK 为基准。** Java、Python 和 Node.js 版沿用 Agent、Environment、Session 和 Event 的资源语义。其他厂商由适配器映射到同一套调用；切换到满足任务要求的厂商时，业务代码只需换一处绑定。 <a href="https://github.com/anthropics/anthropic-sdk-java/tree/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta" target="_blank" rel="noopener noreferrer">Anthropic Java SDK 源码</a>

## 从一个 endpoint 跑通第一轮

在根目录执行 `mvn install`，应用引入 `io.zeroharness:managed-agent-sdk:0.1.0-SNAPSHOT`。
按厂商保存 endpoint、凭据和资源 ID 后，改 `MA_PROVIDER` 即可切换，`MA_ENDPOINT` 可临时覆盖地址。十一个产品共用同一条示例命令 `mvn -q -pl examples exec:java -Dexec.args=Hello`。
<a href="examples/README.md" target="_blank" rel="noopener noreferrer">运行可切换厂商的示例</a> · <a href="managed-agent-redis/README.md" target="_blank" rel="noopener noreferrer">可选 Redis 跨实例接力</a>

```java
try (var client = ManagedAgents.connect(endpoint, apiKey)) {
    var turn = client.submit(agentId, environmentId, "Hello");
    var reply = client.await(turn, Duration.ofMinutes(2));
    System.out.println(reply.state() + " " + reply.text());
}
```

<a href="contracts/runtime/README.md" target="_blank" rel="noopener noreferrer">三端共享契约与 Redis 跨语言接管验证</a>

## Managed Agent 的优点

- **少搭一套运行时**：平台维护推理循环和上下文，代码可在隔离沙箱中执行。
- **长任务可后台运行**：客户端重连后可查看已保存的进度和结果。
- **项目约定可复用**：挂载记忆库后，新会话也能读取已有约定。

<a href="https://platform.claude.com/docs/en/managed-agents/overview" target="_blank" rel="noopener noreferrer">Claude 托管运行时</a> · <a href="https://docs.qoder.com/cloud-agents/sessions" target="_blank" rel="noopener noreferrer">Qoder 会话恢复</a> · <a href="https://platform.kimi.com/docs/hosted-agents/memory" target="_blank" rel="noopener noreferrer">Kimi 记忆库</a>

## 哪些厂商已经替你跑 Agent 循环？

十一个产品共用 `submit / await` 文本入口，已通过本地协议测试。覆盖范围为新会话的单轮文本任务，真实租户联调仍待完成。支持原生 Session/Event 接口的七个适配器可继续使用 `beta()`。

**切换前先看能力差异。** 百炼的创建接口不支持直接声明客户端函数，AWS 的子 Agent 不能继承 inline function。 <a href="docs/provider-capabilities.md" target="_blank" rel="noopener noreferrer">对照 Anthropic 查看各产品能力</a>

同属阿里巴巴的两款产品分别接入。百炼使用工作空间 API Key（`BAILIAN`），Qoder Cloud Agents 托管模式使用 Qoder 访问令牌（`QODER`）。

| 厂商 | Managed Agent 产品 | Java 接入地址（HTTPS） |
| --- | --- | --- |
| Anthropic | <a href="https://platform.claude.com/docs/en/managed-agents/sessions" target="_blank" rel="noopener noreferrer">Claude Managed Agents</a> | `https://api.anthropic.com/v1` |
| 智谱 | <a href="https://docs.bigmodel.cn/cn/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">Z Managed Agents</a> | `https://agent-api.bigmodel.cn/api/agent/managed` |
| Kimi | <a href="https://platform.kimi.com/docs/hosted-agents/overview" target="_blank" rel="noopener noreferrer">Kimi Hosted Agents</a> | `https://api.moonshot.cn/v1` |
| 阿里巴巴 | <a href="https://help.aliyun.com/zh/model-studio/session-api/" target="_blank" rel="noopener noreferrer">阿里云百炼 Managed Agents</a> | `https://{workspace_id}.cn-beijing.maas.aliyuncs.com/api/v1/agentstudio` |
| 阿里巴巴 | <a href="https://docs.qoder.com/cloud-agents/overview" target="_blank" rel="noopener noreferrer">Qoder Cloud Agents</a> | `https://api.qoder.com/api/v1/cloud` |
| 火山引擎 | <a href="https://docs.volcengine.com/docs/ark/start-session?lang=zh" target="_blank" rel="noopener noreferrer">方舟 Managed Agents</a> | `https://ark.cn-beijing.volces.com/api/v3` |
| 美团 | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">CatPaw Managed Agents</a> | `https://api.catpaw.meituan.com/v1` |
| OpenAI | <a href="https://developers.openai.com/api/docs/guides/agents-api/architecture" target="_blank" rel="noopener noreferrer">Agents API（托管 Codex）</a> | `https://api.openai.com/v1` |
| Google | <a href="https://ai.google.dev/gemini-api/docs/custom-agents" target="_blank" rel="noopener noreferrer">Gemini Managed Agents（可配置的 Antigravity）</a> | `https://generativelanguage.googleapis.com/v1beta` |
| Microsoft | <a href="https://learn.microsoft.com/azure/foundry/agents/concepts/prompt-agents" target="_blank" rel="noopener noreferrer">Foundry Prompt Agents</a> | `https://{resource}.services.ai.azure.com/api/projects/{project}/agents/{agent}/endpoint/protocols/openai` |
| AWS | <a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-vs-runtime.html" target="_blank" rel="noopener noreferrer">Amazon Bedrock AgentCore harness</a> | `https://bedrock-agentcore.{region}.amazonaws.com` |

## 美团 CatPaw 的「脑手分离」架构

CatPaw Harness 规划步骤、选择工具。沙箱隔离执行代码和文件操作，服务端工具独立执行。顶部的 Session Queue 记录事件，供 Harness 重启后恢复上下文。

![美团妙手脑手分离架构：左侧为 Harness 决策循环，右侧为沙箱和服务端工具，顶部为可恢复事件队列](assets/catpaw-brain-hand-decoupling.png)

<a href="https://catpaw.meituan.com/docs#/agent/architecture" target="_blank" rel="noopener noreferrer">来源：美团妙手 Managed Agents 技术架构</a>
