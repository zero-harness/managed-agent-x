# 🚀 Managed Agent X · Java SDK

<a href="README.md" target="_blank" rel="noopener noreferrer">简体中文</a> · **English**　|　<a href="https://github.com/zero-harness/managed-agent-x" target="_blank" rel="noopener noreferrer">Java</a> · <a href="https://github.com/zero-harness/managed-agent-python" target="_blank" rel="noopener noreferrer">Python</a> · <a href="https://github.com/zero-harness/managed-agent-x-nodejs" target="_blank" rel="noopener noreferrer">Node.js</a>

> 🔥 **It’s 2027. You’re tuning the ReAct loop in your agent harness. The team next door just got its first PR from a cloud agent.**
>
> The loop takes a few lines. The hard part comes at 2 a.m. Your agent just filed a ticket and the connection dropped. Would you hit retry?

## Why Zero Harness?

We want teams to build agent applications with a harness supplied and operated by their cloud provider. The provider runs the model and tool loop and maintains session state. Developers define the task, connect their business tools, and decide which actions need approval.

**Managed Agent X takes Anthropic’s Claude Managed Agents SDK as its baseline.** The Java, Python, and Node.js editions follow its Agent, Environment, Session, and Event semantics. Adapters map other providers onto the same calls so an application can switch to another provider that meets its requirements by changing one binding. <a href="https://github.com/anthropics/anthropic-sdk-java/tree/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta" target="_blank" rel="noopener noreferrer">Anthropic Java SDK source</a>

## Run a text turn from an endpoint

Install the reactor with `mvn install`, then depend on `io.zeroharness:managed-agent-sdk:0.1.0-SNAPSHOT`.
Configure each account once with `MA_<PROVIDER>_ENDPOINT` and its credentials and resource IDs. Select it with `MA_PROVIDER`, or override its address with `MA_ENDPOINT`. Run the same command for every provider: `mvn -q -pl examples exec:java -Dexec.args=Hello`.
<a href="examples/README.md" target="_blank" rel="noopener noreferrer">Run the switchable example</a> · <a href="managed-agent-redis/README.md" target="_blank" rel="noopener noreferrer">Optional multi-instance Redis relay</a>

```java
try (var client = ManagedAgents.connect(endpoint, apiKey)) {
    var turn = client.submit(agentId, environmentId, "Hello");
    var reply = client.await(turn, Duration.ofMinutes(2));
    System.out.println(reply.state() + " " + reply.text());
}
```

<a href="contracts/runtime/README.md" target="_blank" rel="noopener noreferrer">Cross-language contract suite and Redis takeover tests</a>

## Why use a managed agent?

- **Less infrastructure to maintain.** The platform manages the agent loop and context. Code can run in an isolated sandbox.
- **Long tasks can run in the background.** Reconnect to check saved progress and results.
- **Project conventions carry over.** Attach a memory store so new sessions can read the same conventions.

<a href="https://platform.claude.com/docs/en/managed-agents/overview" target="_blank" rel="noopener noreferrer">Claude runtime</a> · <a href="https://docs.qoder.com/cloud-agents/sessions" target="_blank" rel="noopener noreferrer">Qoder sessions</a> · <a href="https://platform.kimi.com/docs/hosted-agents/memory" target="_blank" rel="noopener noreferrer">Kimi memory</a>

## Who already runs the agent loop for you?

All eleven products use the same `submit / await` API for a text turn in a fresh session. Coverage comes from local wire tests. Live tenant acceptance is pending. The seven Session/Event adapters also expose the lower-level `beta()` interface.

**Check capabilities before switching.** Bailian’s create API cannot declare client functions directly, and AWS subagents cannot inherit inline functions. <a href="docs/provider-capabilities.en.md" target="_blank" rel="noopener noreferrer">Compare all eleven products against Anthropic</a>

Alibaba has two entries. Model Studio uses a workspace API key (`BAILIAN`), while Qoder Cloud Agents in Managed Mode uses a Qoder access token (`QODER`).

| Provider | Managed Agent product | Java endpoint (HTTPS) |
| --- | --- | --- |
| Anthropic | <a href="https://platform.claude.com/docs/en/managed-agents/sessions" target="_blank" rel="noopener noreferrer">Claude Managed Agents</a> | `https://api.anthropic.com/v1` |
| Z.ai | <a href="https://docs.bigmodel.cn/cn/managed-agents/quickstart" target="_blank" rel="noopener noreferrer">Z Managed Agents</a> | `https://agent-api.bigmodel.cn/api/agent/managed` |
| Kimi | <a href="https://platform.kimi.com/docs/hosted-agents/overview" target="_blank" rel="noopener noreferrer">Kimi Hosted Agents</a> | `https://api.moonshot.cn/v1` |
| Alibaba | <a href="https://help.aliyun.com/zh/model-studio/session-api/" target="_blank" rel="noopener noreferrer">Alibaba Cloud Model Studio Managed Agents</a> | `https://{workspace_id}.cn-beijing.maas.aliyuncs.com/api/v1/agentstudio` |
| Alibaba | <a href="https://docs.qoder.com/cloud-agents/overview" target="_blank" rel="noopener noreferrer">Qoder Cloud Agents</a> | `https://api.qoder.com/api/v1/cloud` |
| Volcengine | <a href="https://docs.volcengine.com/docs/ark/start-session?lang=zh" target="_blank" rel="noopener noreferrer">Ark Managed Agents</a> | `https://ark.cn-beijing.volces.com/api/v3` |
| Meituan | <a href="https://catpaw.meituan.com/docs#/agent/api-reference" target="_blank" rel="noopener noreferrer">CatPaw Managed Agents</a> | `https://api.catpaw.meituan.com/v1` |
| OpenAI | <a href="https://developers.openai.com/api/docs/guides/agents-api/architecture" target="_blank" rel="noopener noreferrer">Agents API (managed Codex harness)</a> | `https://api.openai.com/v1` |
| Google | <a href="https://ai.google.dev/gemini-api/docs/custom-agents" target="_blank" rel="noopener noreferrer">Gemini Managed Agents (configurable Antigravity)</a> | `https://generativelanguage.googleapis.com/v1beta` |
| Microsoft | <a href="https://learn.microsoft.com/azure/foundry/agents/concepts/prompt-agents" target="_blank" rel="noopener noreferrer">Foundry Prompt Agents</a> | `https://{resource}.services.ai.azure.com/api/projects/{project}/agents/{agent}/endpoint/protocols/openai` |
| AWS | <a href="https://docs.aws.amazon.com/bedrock-agentcore/latest/devguide/harness-vs-runtime.html" target="_blank" rel="noopener noreferrer">Amazon Bedrock AgentCore harness</a> | `https://bedrock-agentcore.{region}.amazonaws.com` |

## How Meituan CatPaw separates planning from execution

The CatPaw harness plans each step and selects a tool. Sandboxes isolate code execution and file operations, while server tools run independently. The session queue records events so the harness can rebuild its context after a restart.

![CatPaw architecture with the harness on the left, sandboxes and server tools on the right, and a recoverable event queue above](assets/catpaw-brain-hand-decoupling.png)

<a href="https://catpaw.meituan.com/docs#/agent/architecture" target="_blank" rel="noopener noreferrer">Source: Meituan CatPaw Managed Agents architecture</a>
