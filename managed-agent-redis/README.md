# Redis Streams 跨实例接力

同一轮任务只有持有租约的 worker 可以写事件。HTTP 请求可以落到任意实例，读者用自己的 SSE `Last-Event-ID` 从 Redis 接着读。前端断线不会取消后台任务。未使用接力模块的应用仍可直接连接厂商。

在 Java 应用引入 `io.zeroharness:managed-agent-redis:0.1.0-SNAPSHOT`，向 `RedisRunRelay` 注入应用管理的 `JedisPooled`。Java、Python、Node.js 使用同一协议。下游 Web 框架和上游厂商 SDK 都无需运行在同一进程。

## 对话请求如何落到任意机器

1. 应用先鉴权，将租户、用户与会话绑定成稳定的授权作用域。为本轮分配唯一 run ID。把原厂商、租户、资源及配置版本对应的绑定名称保存在应用的任务记录中。
2. 在独立于 HTTP 请求的后台执行器运行 `RedisTurnWorker.start`。相同绑定和输入的重复请求可以读取已有结果。同一 run 改输入会收到 `RUN_CONFLICT`。只有首次受理者可以提交上游任务。
3. 提交后 worker 立即保存厂商引用。七家 Session/Event 适配器转发完整消息，再发布本轮结果。临时 token 预览缺乏稳定身份，此版本不跨实例重放。另三家读取原任务状态；AWS 在原进程消费二进制流，得到结果后写入 Redis。
4. 任意 HTTP 实例用 `read(after)` 读取整批事件，用 Redis 条目 ID 作下游 SSE ID。初始游标是 `0-0`。客户端处理成功后保存游标；同一条事件可能再次送达，按 ID 去重。所有订阅者独立读，不使用会把事件分给不同读者的消费组。
5. 应用的后台调度器定期对自己的未完成任务调用 `recover()`。其他 worker 的租约有效时立即返回。接管后只能按原绑定和已保存引用读取；旧 worker 的追加、续租与释放都会被拒绝。不会因接管而再次提交。原进程在回执落库前退出或 AWS 的流无法恢复时，写入 `UNKNOWN`。前端可看见已经保存的前缀。

`NEEDS_ACTION` 结束本轮观察并保留待处理标识，后续工具回填仍按厂商能力处理。授权、工作队列的持久化和调度、业务操作幂等、最终聊天记录由宿主应用负责。调用端应在允许的重放期限内重连，过期后只查持久记录，使用新的 ID 发起新工作。

## 三端共用的协议 v1

- 键前缀为 `max:relay:v1:{scope64.run64}`。两个值各自按 UTF-8 编码，再做无填充 base64url。后缀分别为 `:state`、`:events`、`:lease`，属于同一个 Redis Cluster slot。
- `claim(binding, fingerprint)` 原子返回 `new / busy / takeover / closed`。省略 fingerprint 表示仅恢复。绑定必须标识原厂商账号及部署版本。三端 worker 的绑定为 `provider/binding`，输入摘要为 agent、environment、text 各字段依次写入四字节大端字节数和 UTF-8 正文后的 SHA-256 小写十六进制；null 的长度写 -1。
- Writer 的 `bind(reference)` 保存不可变的上游引用。三端使用含 `sessionId`、`inputId` 的 JSON。持租者定期 `renew()`，完成或交接后 `release()`。默认租约 15 秒，建议每三分之一租期续租。每次追加都原子校验随机写入令牌。
- `publish(sourceId, type, data, terminal)` 接受稳定来源 ID 和已编码 JSON 字符串。重复提交相同字段和字节返回原 Redis ID；改写同一来源会冲突。终态和最后一条事件原子落库。
- `read(after)` 最多返回 64 条，按 Redis ID 升序；`closed` 表示已经读到最后一条。未知游标报 `CURSOR_GAP`，记录缺失报 `RUN_EXPIRED_OR_MISSING`。首次受理与恢复操作必须区分，防止把过期任务当成新任务重发。
- 状态和事件在最后一次续租或写入后保留 24 小时。每轮最多 8192 条，最后一个位置保留给终态，每条 data 上限 1 MiB。超限时 worker 在保留位置写入 `UNKNOWN / relay_capacity_exceeded`，读者可以结束等待。Redis 应配置与业务要求一致的持久化、复制和内存策略；Redis 数据丢失会缩短可恢复范围。

<a href="../examples/README.md#redis-streams-跨实例接力" target="_blank" rel="noopener noreferrer">运行 Java worker 与独立 SSE 读取端</a>

<a href="../contracts/runtime" target="_blank" rel="noopener noreferrer">用真实 Redis 验证 Python、Node.js、Java 互相接管</a>
