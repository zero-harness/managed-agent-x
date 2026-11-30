# RFC 0001 · Managed Agent X SDK 模块与运行契约

基准方向已确定，2026-11-06。Java 首先实现，Python 和 Node.js 共享行为契约。本文自定义类型及方法名为实现提案。

本提案的厂商候选清单已由 <a href="../protocol-review.md" target="_blank" rel="noopener noreferrer">托管协议逐项评审</a> 更新。核心入口要求原生 Session 和 Event。OpenAI 待验，原有四个文本或调用级适配器已移除。

## 基准 SDK 与扩展原则

Zero Harness 的目标是让云厂商直接运行 Harness。公共资源、操作和状态以 Anthropic 官方 Java SDK v3.6.0 的 Managed Agents Beta 接口为参照。下列方法已对照该版本源码；公共 SDK 使用自己的数据类型，Anthropic Beta 版本头及 DTO 由适配器封装。

| 上游 Java 服务 | 基准操作 | 本项目首版范围 |
| --- | --- | --- |
| `beta().agents()` | `create / retrieve / list / update / archive`，可访问 `versions()` | 运行时绑定已有 Agent，预留原生版本引用；创建和管理资源归控制面。[AgentService](https://github.com/anthropics/anthropic-sdk-java/blob/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta/AgentService.kt) |
| `beta().environments()` | 创建、读取及管理执行环境 | 原样保留部署绑定给出的环境引用。[EnvironmentService](https://github.com/anthropics/anthropic-sdk-java/blob/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta/EnvironmentService.kt) |
| `beta().sessions()` | `create / retrieve`，会话下有 `events()` 和 `threads()` | 以 Agent 和环境打开 Session，用其引用获取状态或继续同一会话。[SessionService](https://github.com/anthropics/anthropic-sdk-java/blob/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta/SessionService.kt) |
| `beta().sessions().events()` | `send / list / streamStreaming` 分别提交输入、读取持久历史、订阅实时流 | 三个操作分别建模。用主会话停止原因判断本轮结果，完整输出与临时增量分开处理。[EventService](https://github.com/anthropics/anthropic-sdk-java/blob/v3.6.0/anthropic-java-core/src/main/kotlin/com/anthropic/services/blocking/beta/sessions/EventService.kt) |

其他厂商先把原生资源与事件映射到上述行为，再通过能力声明增加扩展。以 Kimi 为例，保存原生流游标做重连，以业务事件 ID 去重，把待处理工具转换成同样的待操作结果。适配器没有证据证明的语义保持 unknown。契约测试按基准行为判定兼容性；共享接口不承诺 Java 源码可直接替换官方客户端。

## 1. 一次任务，两种身份

业务给名为 `research` 的 Agent 派发任务。在同一会话里，上午的报告已经完成，下午的报告仍在等工具审批。应用重启后，必须能找回**下午那次任务**和它的待审批项。只保存一个 Session ID 会把这两次工作混在一起。

据此区分三个对象：

| 对象 | 业务用途 | 生命周期 |
| --- | --- | --- |
| `AgentBinding` | 用逻辑名选择厂商账号、区域、已配置的 Agent 版本、环境及所需能力 | 部署时配置，新任务可换绑定 |
| `SessionRef` | 在一段远程对话中继续工作 | 可跨多轮，始终归属原厂商和租户 |
| `ExecutionRef` | 找回一次已受理的输入，查询它的结果或处理待操作项 | 对应一次任务；有原生 Turn ID 时直接使用，否则记录会话、输入事件及观察边界 |

v0.1 的基础入口是 Session 和 Event。业务可直接创建会话、发事件、查历史和观察事件流。在这层之上，便利方法 `submit(binding, task)` 为任务建立独立执行并返回 `ExecutionRef`。切换绑定只作用于新工作。恢复旧工作时按引用内的厂商、租户、区域和绑定版本寻址；原映射不可用时返回明确错误。

## 2. Java 模块及依赖

建议以 JDK 17、Maven 多模块起步。应用安装 core 及所用的 provider，连接和凭据由应用装配。SDK 直接访问厂商 API。

| 模块或目录 | 负责 | 公开边界 |
| --- | --- | --- |
| `managed-agent-core` | 业务入口、引用和结果类型、能力校验、等待与超时语义 | 应用使用 `ManagedAgents`。提供给适配器的接口放在同一模块的 `spi` 包 |
| `managed-agent-anthropic` | Claude 的资源绑定、版本头、事件解码、回填和历史补查 | 暴露适配器和类型化配置，依赖 core |
| `managed-agent-kimi` | Kimi 的资源绑定、用户事件、原生流游标和工具回填 | 同上，独立引入及测试 |
| `contracts/` | 三门语言共用的脱敏协议样本、输入步骤、预期事件与结果 | 作为版本化测试数据发布，仅测构建引用。各语言用自己的测试框架读取 |

```mermaid
flowchart LR
    App[业务应用] --> Core[Core · 业务 API 与运行契约]
    Core --> SPI[Provider 接口]
    A[Anthropic 适配器] -. 实现 .-> SPI
    K[Kimi 适配器] -. 实现 .-> SPI
    A --> Claude[Claude Managed Agents]
    K --> Kimi[Kimi Hosted Agents]
```

应用在启动时显式注册所需适配器，并把逻辑名绑定到注入的配置。Core 负责在写请求前核对能力、把调用分派给正确适配器，提供阻塞等待的便利方法。适配器负责原生 API 操作的顺序、鉴权、HTTP/SSE、分页及重连。厂商 DTO 和密钥停留在模块内部。首版用两个独立适配器验证边界；出现确实重复的传输代码时再提取共享实现。

## 3. 业务 API 与适配器接口

以下 Java 片段是调用形态草案。假设应用启动时已为 `research` 注册绑定，`jobs` 为业务自身的持久化存储。

```java
ExecutionRef ref = agents.submit("research", Task.text("汇总今天的客户反馈"));
jobs.save(jobId, ref);

// 可以在另一个进程中执行
ExecutionView view = agents.await(jobs.load(jobId), Duration.ofMinutes(2));
if (view instanceof Completed done) {
    publish(done.outputs());
} else if (view instanceof NeedsAction pending) {
    showActions(jobId, pending.actions());
}
```

| 操作 | 语义 |
| --- | --- |
| `submit(binding, task)` | 建立本轮的观察边界并提交。成功返回已受理的引用。写入结果不明时携带已知标识返回 `SubmissionUnknown` |
| `inspect(ref)` / `await(ref, timeout)` | 查询本轮快照，或等待完成、失败、中断、需要操作。等待超时返回仍可查询的当前快照；远程执行可继续 |
| `openSession(binding)` / `submit(session, task)` | 在支持续轮的绑定上复用远程上下文，每次提交分别返回执行引用 |
| `observe(ref, checkpoint)` | 在支持事件读取的绑定上以可关闭的流读取事件，允许重复投递。关闭流释放本地连接 |
| `respond(actionRef, decisionOrResult)` | 按动作类型提交批准、拒绝或自定义工具结果。保留原生调用及批次标识，之后继续观察原执行 |
| `interrupt(ref)` | 有相应作用域能力时才发出远端中断。收到受理后仍需观察实际终态 |

首版两个适配器的 SPI 需提供绑定能力、创建及查询 Session、发送事件、读取历史、订阅事件流。Core 在其上提供提交任务和等待结果。审批回填、中断和恢复保证按**绑定和作用域**声明，例如主会话审批与子 Agent 审批分别声明。必需能力为未知或不可用时，SDK 在首次远程写入前失败，并给出缺少的能力。能否执行一次任务与能否恢复这一次执行分别验证；首版正式发布要求两者都通过。

## 4. 状态、失败与恢复

正常路径为 `Accepted → Running → Completed`。需要人工或客户端工具时进入 `NeedsAction`，全部阻塞项处理后继续运行。供应商也可结束为 `Failed` 或 `Interrupted`。某些调用会跳过客户端未观察到的中间状态。SDK 只在本轮归属和终态都有依据时交付最终结果。

| 故障或边界 | SDK 的行为 |
| --- | --- |
| 提交后丢失 HTTP 回执，或进程在受理与保存引用之间退出 | 业务可在提交前持久化自己的请求 ID；只有厂商保证幂等或提供可靠查询时才能据此自动恢复。无法查明时进入人工核对流程，禁止透明重发。部分创建的 Session 通过已知引用返回给调用方 |
| SSE 断开、重放或预览丢帧 | 以持久化完整事件 ID 去重，用最终消息覆盖预览。应用完成业务处理后再保存 checkpoint。若历史过期且无法补齐，暴露 `HistoryGap` 与最后可信位置 |
| 不同线程的 idle、上一轮迟到的结果、多个客户端同时写入 | 优先按原生执行 ID 或输入关联。只有会话事件的厂商，便捷入口使用独占会话；复用会话要求调用方保证单写者、同一时刻一个在途任务。无法证明归属时报告 `OutcomeUnknown` |
| 工具已经创建工单，客户端在回填前崩溃 | 对客户端工具，业务以持久化 `ActionRef` 去重，并使用工单系统的幂等键或核对已有工单，再回填既有结果。对厂商执行的工具，只恢复观察。SDK 不承诺跨系统恰好执行一次 |

`ExecutionRef`、`ActionRef`、`Checkpoint` 均采用带格式版本、可跨语言序列化的结构。适配器持有内部定位字段，应用原样存取。恢复时验证 provider、资源作用域和格式版本。原生报错保留请求 ID、错误码及重试提示；默认日志不记录提示词、工具参数和凭据。

## 5. 用厂商协议检验抽象

| 厂商 | 如何标识与观察一轮任务 | 设计得到的约束 |
| --- | --- | --- |
| Anthropic · 首个基准 | 在绑定 Agent 和 Environment 的 Session 中提交用户事件。结合本轮会话状态与停止原因区分完成或待操作。重连时先开流并缓冲，再查历史、合并去重 | 保存本轮输入边界，区分 session/thread 和预览/完整消息。[事件协议](https://platform.claude.com/docs/en/managed-agents/events-and-streaming) |
| Kimi · 第二个实现 | Session 接受用户事件。SSE 恢复游标、业务事件 ID、历史分页 token 各有用途；待操作项通过事件 ID 定位 | 把恢复位置封装为 checkpoint。调用方无需知道应传哪个 header 或 query 参数。[事件与游标](https://platform.kimi.com/docs/hosted-agents/event-stream) |
| OpenAI · 结构对照 | Session 下有原生 Turn，可用其状态和已保存的输出定位本轮结果 | 执行引用可直接指向原生 Turn，业务 API 可继续使用相同的 submit/inspect 语义。[Session 与 Turn](https://developers.openai.com/api/docs/guides/agents-api/sessions) |

百炼 Managed Agents、CatPaw、Qoder Managed Mode、智谱和方舟已按会话事件协议纳入。OpenAI 待验证 Turn/Item 与实时事件的对应关系。Google、Foundry 和 AWS 原有调用级接入已移除。

## 6. 控制面与交付顺序

平台持有 Agent 配置、沙箱、上下文和记忆。v0.1 消费预建资源。下一阶段单独设计 `AgentSpec → validate → create/get → AgentBinding`，先统一名称、指令、厂商模型选择器和必需工具，输出原生资源引用及可用版本。模型 ID、环境、凭据和记忆库按厂商配置。创建部分成功时返回资源引用，便于继续或清理。这样可以给部署流程管理权限，给业务应用运行权限。

| 里程碑 | 可检验的结果 |
| --- | --- |
| M1 · Java 两家运行时 | 同一程序切换绑定后能提交、取回最终消息。复用会话运行两轮，确认第二轮能使用第一轮的上下文 |
| M2 · 恢复与回填 | 每家在真实测试账号验证任务中途断流、应用重启后续读、待审批项回填。用协议样本注入重复事件、旧 idle、写入回执丢失和历史缺口，核对行为与第 4 节一致 |
| M3 · 跨语言与扩展 | Python、Node.js 读取同版契约样本，产出等价结果与错误。新增 provider 单独记录协议版本、测试范围和验证日期。核心用例与真实账号冒烟均通过后标记已支持 |

**实施决定**：按 Anthropic 资源语义启动 Java M1，使用 Kimi 验证第二种协议。执行引用和等待结果作为资源 API 上的便利层。设计中的能力须经对应里程碑验证后才能对外标记为已支持。
