# 离线 Event 性能回归

本次新增可复现的 CI 基准，历史 2026-12 压测仅存报告和 CSV，不能直接复用原始程序或跨机器比较绝对吞吐。新旧插件与纯官方 Agent 使用同一 Runner、相同 Spring 依赖及同一 Agent 发行包；默认对照 PR base SHA。Boot 2.3/JDK8 与 Boot 3.5/JDK21 各自独立比较。每种模式三次独立 JVM，交替旧/新顺序，每个场景预热 1.5 秒、测量 2 秒，384 MiB 固定堆，4 个可见 CPU，Xbatch、关闭分层编译。无 OAP（127.0.0.1:1，keep_tracing=true，全量采样；ignored20 用空操作名制造确定性忽略上下文）。不测 OAP 存储或上报网络。

场景：1/20 个同步计数监听器、5 个计算监听器、20 个监听器已有父 Span、20 个监听器已有忽略上下文、5 个异步监听器（等待全部回调）、命令式 AFTER_COMMIT 事务回调。每个场景检查回调数量、Span 类型和发布线程上下文清理，测量吞吐、P50/P95/P99、发布线程分配字节。延迟 0.1 微秒分桶，超过 10 ms 单独计数。异步分配不包含工作线程。真实业务及采样比例不能直接由微基准推导。

模式：官方 Agent baseline（未安装扩展）、事件 JAR installed disabled、仅发布、完整、仅监听器、仅已有上下文；两版本相同设置（仅发布/仅监听关闭事务），线程池指标插件不安装，官方 JDK 线程池传播保持启用。历史报告保持不变。

PR 添加 benchmark 标签按需触发 Offline event benchmark；标签保留期间后续提交也执行。普通 PR/main 不跑压测。也可手动指定旧提交 SHA。GitHub Actions Job Summary 输出三轮中位数及同比；Artifacts 保存逐轮 CSV、环境、插件哈希和每个 JVM 日志。CI 共享机器结果有波动，不设硬性吞吐门槛。

## Active-only 优化路径

当 `TRACE_ONLY_ACTIVE=true` 时，公共事件插件不再对每次 `doInvokeListener` 使用 V2 MethodDelegation。它改为在 `getApplicationListeners(event, eventType)` 返回时进行一次拦截：无有效父 Span 或事件过滤未命中时，原样返回 Spring 的监听器集合；存在有效父 Span 时，返回保持原顺序的轻量集合视图，由监听器包装器在回调时创建/结束 Listener Span。

监听器执行计划按弱身份引用缓存，缓存值只保存元数据，不持有业务监听器。每次分发生成的包装器会强引用本次监听器，直到同步回调结束或异步任务执行完毕，避免异步任务排队期间原型监听器被提前回收；包装器随任务生命周期结束后可回收，不会通过静态缓存延长应用上下文生命周期。Spring 6.1+ 的 `ApplicationListener.supportsAsyncExecution()` 也会委托给原监听器，保留其异步执行能力声明。

该路径保留 active-only 下的发布 Span、普通监听器 Span、事务分发 Span（按原开关）以及异常标记。默认 `TRACE_ONLY_ACTIVE=false` 的完整追踪路径不变。自定义 Multicaster 不匹配 `SimpleApplicationEventMulticaster` 时不走此优化路径。

### Active-only 专项压测结果（2026-12-02）

同一 GitHub Runner、相同 SkyWalking Agent 9.6.0 和 Spring 依赖，对比优化前后；JDK 8 + Boot 2.3、JDK 21 + Boot 3.5 各进行 3 次独立 JVM。每个场景预热 1.5 秒、测量 2 秒，固定 384 MiB 堆、4 个可见 CPU，不连接 OAP。以下为三轮汇总值；吞吐变化和分配变化均为优化后相对优化前。

| Active-only 场景 | JDK 8 吞吐变化 | JDK 8 分配变化 | JDK 21 吞吐变化 | JDK 21 分配变化 |
|---|---:|---:|---:|---:|
| 20 个普通同步监听器，无父 Span | +346.9% | -75.4% | +414.5% | -74.4% |
| 20 个监听器，忽略上下文 | +715.3% | -93.9% | +633.9% | -91.2% |
| 20 个监听器，有父 Span | +137.3% | -62.2% | +106.3% | -53.3% |
| 5 个计算监听器 | +2.1% | -43.2% | +2.1% | -41.7% |
| 5 个异步监听器 | +16.7% | +7.4% | +29.9% | +11.3% |

20 个监听器场景的 P99 延迟（优化前 → 优化后，微秒）：

| 场景 | JDK 8 | JDK 21 |
|---|---:|---:|
| 普通同步监听器 | 4.0 → 0.9 | 3.9 → 0.7 |
| 忽略上下文 | 9.8 → 1.0 | 8.7 → 1.1 |
| 有父 Span | 18.7 → 6.1 | 15.4 → 6.6 |

异步场景的分配量只统计发布线程，不包含工作线程；该场景吞吐和 P99 有改善，但发布线程分配量增加约 7%–11%，因此不把它解释为所有场景都零开销。计算监听器场景主要由业务计算主导，吞吐基本持平。以上是离线微基准，不代表生产流量下的绝对吞吐或 OAP 上报性能；原始 CSV、环境信息及 JVM 日志保存在 GitHub Actions 的 `event-benchmark-boot2.3-java8` 和 `event-benchmark-boot3.5-java21` artifacts 中。
