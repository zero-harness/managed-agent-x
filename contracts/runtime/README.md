# 三端共享运行时契约

三门语言运行各自的原生 SDK。测试启动一个本地 HTTP 服务，模拟七个已准入产品的会话协议，通过 JSON Lines 驱动每个 SDK。相同断言检查提交次数、输入与回复的归属、分页重试、SSE 去重、暂停原因、鉴权失败和提交结果不明。每个适配器都要通过同一会话两轮输入及按第一轮回执恢复的用例。四种已移除的协议分别验证官方地址、显式网关和错误标注的厂商，要求在发请求前拒绝。

将三个仓库按仓库名检出到同一目录。使用 JDK 17+、Maven 3.9+、Python 3.9+ 虚拟环境和 Node.js 20+。从 Java 仓库根目录运行以下命令。依赖安装后，协议用例只访问本机。

```sh
mvn install
python -m pip install '../managed-agent-python[redis]'
npm --prefix ../managed-agent-x-nodejs ci

python contracts/runtime/check.py mvn -o -q -pl examples exec:java \
  -Dexec.mainClass=io.zeroharness.managedagents.examples.RuntimeContractDriver -Dexec.classpathScope=test
python contracts/runtime/check.py python ../managed-agent-python/tests/contract_driver.py
python contracts/runtime/check.py node ../managed-agent-x-nodejs/test/contract-driver.js
```

跨语言接管测试需要单独的本地 Redis 6.2+ 实例。每次使用新的 run ID，运行后由协议 TTL 清理。当一个 worker 提交完任务，另一种语言重复提交时，测试会核对上游的实际写请求数。测试还会在上游 SSE 打开后杀掉 Python 生产进程，等租约自然到期，由 Node.js 根据已保存的回执补齐结果。三种 HTTP 读取端都验证游标续读，超出容量的 run 也须返回终态。

```sh
python contracts/runtime/check_relay.py --redis-port 6379
mvn -o -Drelay.test.port=6379 verify
```

协议测试验证 SDK 与固定样本之间的行为。厂商在线版本、已开通模型和账号权限仍需在目标租户验证。
