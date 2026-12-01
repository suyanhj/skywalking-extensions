# 插件 Demo 手动验证

本地测试服务，默认 Spring Boot 2.3 / Java 8+，不依赖 Redis、MySQL 或其他服务，不用于生产。

1. 修改 `demo/agent.yml` 的 oap 为 OAP gRPC 地址（host:11800，而非 GraphQL 12800）。
2. 在项目根目录执行 `bash scripts/build.sh -DskipTests`，再执行 `bash scripts/start.sh`。已打包时只需启动，不会执行 Maven。使用 -Pboot-2.7 或 -Pboot-3.5 切换 Boot（3.5 使用 JDK 21）。启动脚本复用最后构建的 Demo JAR，刷新 demo/target 中可丢弃的 Agent 副本，要求两个扩展 JAR 及官方线程池插件版本匹配。demo/agent.yml 只允许平铺单行标量，不支持嵌套键、行内注释、多行值。仅重建 Demo 可运行 `bash scripts/build.sh -pl demo` 并选择 Boot profile。
3. 访问 http://127.0.0.1:18080/demo 查看接口列表，默认仅绑定本机。start.sh 支持 Spring Boot 参数，例如 --server.port=18081。
4. 调用测试接口，通过返回的 traceId 或服务名 skywalking-extension-demo 在 OAP/Horizon 查询。等待 Agent 注册及 Segment 入库；OAP 采样可能丢弃链路，必要时为测试服务设 100% 采样。

```bash
curl -X POST http://127.0.0.1:18080/demo/events/sync
curl -X POST http://127.0.0.1:18080/demo/events/async
curl -X POST http://127.0.0.1:18080/demo/events/nested
curl -X POST http://127.0.0.1:18080/demo/events/error
curl -X POST http://127.0.0.1:18080/demo/events/empty
curl -X POST 'http://127.0.0.1:18080/demo/events/transactional?commit=true'
curl -X POST 'http://127.0.0.1:18080/demo/events/transactional?commit=false'
curl -X POST 'http://127.0.0.1:18080/demo/events/payload?async=false&condition=true'
curl -X POST 'http://127.0.0.1:18080/demo/events/payload?async=true&condition=true'
curl -X POST 'http://127.0.0.1:18080/demo/events/payload?async=true&condition=false'
curl -X POST 'http://127.0.0.1:18080/demo/threadpool/load?tasks=10&millis=2000'
curl http://127.0.0.1:18080/demo/threadpool/status
curl -X POST 'http://127.0.0.1:18080/demo/spans/repeat?count=100&error=true'
curl -X POST 'http://127.0.0.1:18080/demo/spans/repeat?count=600'
```

| 场景 | 预期观察结果 |
| --- | --- |
| sync / async | 分发和监听器 Span，异步保留原执行器 Wrapper 与传播后的 Trace ID |
| nested | 父事件发布子事件，检查引用关系 |
| error / empty | 监听器错误 Span / 无监听器分发，不泄漏上下文 |
| transactional | 独立同步上下文，模拟 Spring 事务同步，无数据库；提交执行 BEFORE_COMMIT、AFTER_COMMIT、AFTER_COMPLETION；回滚执行 AFTER_ROLLBACK、AFTER_COMPLETION。发布与实际 process 不同，事务 dispatch 默认关闭 |
| payload | 真实 Payload 类型、同步/异步注解监听方法；条件 false 跳过业务方法，分发 Span 可能保留 |
| load | 2 个工作线程 + 4 个队列槽位，超出可能拒绝，观察队列及完成情况；事件使用独立 DemoEvent- 池以免影响生命周期事件 |
| repeat 100 | 多个连续 Demo/repeated Span，可选 Demo/failure 错误，未来可用于折叠 |
| repeat 600 | Span 上限 500 时部分不记录，callsExecuted 是实际调用数而非存储数 |

当前模板下可通过 SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH=true 或对应 JVM 属性开启事务注册尝试 Span。

Demo 加载只读 ThreadPool Monitor。在 OAP/Horizon 检查原生 meter_thread_pool；官方 threadpool 规则启用时无需新增 MAL。Span Grouping 暂缓，repeat 接口可用于检查原始链路和 Span 上限。CI 验证无 Agent 的接口、真实 Agent 插件行为及无 OAP 的真实 Agent Demo HTTP 回调，OAP 联调独立进行。

对比有无扩展插件时，可直接用匹配的官方 Agent 启动已打包 Demo，并保持 Agent 环境变量一致。升级时在构建及启动前设置同一 SW_AGENT_VERSION，SW_AGENT_HOME 可选择匹配发行包。环境变量覆盖对应 Demo YAML 配置。

## 生成业务增强规则

构建三个 Java JAR，并通过 `bash scripts/build-generator.sh` 构建或从 GitHub Actions 下载生成器二进制后执行：

```bash
DEMO_ENHANCE=true bash scripts/start.sh
curl http://127.0.0.1:18080/demo/business
```

开启增强时，start.sh 将生成的 agent.properties 合并到 demo/target/agent/config/agent.config，已存在的同名生成属性替换、缺失属性追加，不重复写键；不再通过 JVM -D 传入生成属性。每次启动重新复制 Agent，原始 SW_AGENT_HOME 不变。也可独立运行 `bash scripts/generate-enhance.sh` 或加 --dry-run 预览。独立生成仅需业务 JAR 和生成器，不准备 Agent，也不读取 Event 插件开关。config/enhance.yml 默认仅使用官方 Customize Enhance，Spring Annotation 保留为显式兼容模式，不需业务方法加 Trace 注解。/demo/business?count=3 返回 value=18、description=synthetic:3:2:true:2 及 order（total=270、available=97、settlement.reference=DEMO-270）。count 支持 1～10，默认 3。DemoBusinessFlow 通过 XML 精确匹配 process、validate、calculateTotal/discount、queryStock、settle/receipt，包含同类嵌套调用、Apache HttpClient 4.5.14 真实请求本机 /demo/business/stock（固定约 80ms，使用当前 HTTP 端口）、DemoWorker 线程池异步结算（receipt 固定约 30ms）。无需外网或额外服务。对比 order.remoteTraceId、order.settlement.traceId 与入口 traceId，观察 HTTP Exit/Entry 与异步跨 Segment 的引用。不同 Segment 内的 Span ID 可以重复；未启用生成增强时原生 HTTP 与线程池追踪仍可能存在。在 OAP 核对 Demo/business/describe 实例方法 Span 的 demo.count、demo.label、demo.active、demo.result 四个合成 Tag（示例显式启用采集）。CI 直接读取真实 Agent 完成的 Segment 验证 Tag 及父子关系，不依赖 OAP。详见[生成器指南](../docs/enhance-generator.md)。

## OAP 应用日志

Demo 使用匹配版本的官方 Logback Toolkit，而非自研插件。demo/agent.yml 的 log-report: true（默认）启用 gRPC Appender 并保留控制台日志；设为 false 或 DEMO_LOG_REPORT=false bash scripts/start.sh 可仅输出控制台日志。显式 LOGGING_CONFIG 或 Spring Boot logging.config 优先。日志、Trace、指标共用 OAP gRPC 地址，默认上报器无需额外 Agent 配置。

调用 POST /demo/events/async 产生 INFO（Synthetic event listener），POST /demo/events/error 产生合成 WARN 与堆栈。在 OAP/Horizon Logs 选择 Demo 服务并搜索消息，对比 INFO 的 Trace ID 与接口返回值。WARN 可能在监听器 Span 结束后记录，启动日志不一定有 Trace ID。OAP 必须接收并存储原生日志。CI 验证 Appender 启动和 HTTP 行为，实际投递与关联仍需手动验收；上报器不是持久化日志队列。

## 核对真实 Trace ID 与指标

事件接口返回请求 traceId、callbacks（eventType、listener、thread、traceId）及 traceMatched。true 表示所有已观察回调与请求使用相同非空真实 ID；false 表示请求 ID 有效但有回调缺失或不同；null 表示无回调或无请求追踪（包括未加载 Agent）。还应单独检查 completed 和回调数量。五种事件模式使用固定 HTTP 路径，Endpoint 可区分场景，例如 POST:/demo/events/async。

Event Local Span 使用 spring-annotation 或 spring-tx，Layer 未指定，无 Peer。监听器身份来自适配器构造参数而非私有字段；无法获取时回退为框架身份，可能被默认过滤。默认排除解析为 org.springframework.* 的监听器，官方 JDK Wrapper Segment 仍可能出现。在 Horizon 核对 Span 名称、异常及跨 Segment 引用；Trace ID 相同不代表所有 Span 已存储。sync 的第二个监听器使用方法引用，可能显示合成类；payload 接口验证真实注解方法。

线程池 status 返回九个原生指标名，可与 meter_thread_pool 比较。测试 Gauge 时保持负载跨越至少一个 Agent/OAP 上报周期。Boot CI 用 Python 3 做 HTTP 断言，手动启动 Demo 不需要 Python。重复注册、装饰器保持、CallerRuns 与上下文清理等内部检查留在真实 Agent CI，并非全部提供 HTTP 接口。

通过 JAVA_TOOL_OPTIONS 设置 JVM 属性后重启可验证事件过滤，例如 -Dskywalking.plugin.springevent.trace_listener=false 应抑制普通监听 Span 而不改变执行。SW_PLUGIN_SPRINGEVENT_LISTENER_EXCLUDE_PACKAGES 设为空可观察框架监听器。不修改 UI。
