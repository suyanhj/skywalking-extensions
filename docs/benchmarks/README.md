# 离线 Event 性能回归

本次新增可复现的 CI 基准，历史 2026-12 压测仅存报告和 CSV，不能直接复用原始程序或跨机器比较绝对吞吐。新旧插件与纯官方 Agent 使用同一 Runner、相同 Spring 依赖及同一 Agent 发行包；默认对照 PR base SHA。Boot 2.3/JDK8 与 Boot 3.5/JDK21 各自独立比较。每种模式三次独立 JVM，交替旧/新顺序，每个场景预热 1.5 秒、测量 2 秒，384 MiB 固定堆，4 个可见 CPU，Xbatch、关闭分层编译。无 OAP（127.0.0.1:1，keep_tracing=true，全量采样；ignored20 用空操作名制造确定性忽略上下文）。不测 OAP 存储或上报网络。

场景：1/20 个同步计数监听器、5 个计算监听器、20 个监听器已有父 Span、20 个监听器已有忽略上下文、5 个异步监听器（等待全部回调）、命令式 AFTER_COMMIT 事务回调。每个场景检查回调数量、Span 类型和发布线程上下文清理，测量吞吐、P50/P95/P99、发布线程分配字节。延迟 0.1 微秒分桶，超过 10 ms 单独计数。异步分配不包含工作线程。真实业务及采样比例不能直接由微基准推导。

模式：官方 Agent baseline（未安装扩展）、事件 JAR installed disabled、仅发布、完整、仅监听器、仅已有上下文；两版本相同设置（仅发布/仅监听关闭事务），线程池指标插件不安装，官方 JDK 线程池传播保持启用。历史报告保持不变。

PR 添加 benchmark 标签按需触发 Offline event benchmark；标签保留期间后续提交也执行。普通 PR/main 不跑压测。也可手动指定旧提交 SHA。GitHub Actions Job Summary 输出三轮中位数及同比；Artifacts 保存逐轮 CSV、环境、插件哈希和每个 JVM 日志。CI 共享机器结果有波动，不设硬性吞吐门槛。

## Active-only 优化路径

当 `TRACE_ONLY_ACTIVE=true` 时，公共事件插件不再对每次 `doInvokeListener` 使用 V2 MethodDelegation。它改为在 `getApplicationListeners(event, eventType)` 返回时进行一次拦截：无有效父 Span 或事件过滤未命中时，原样返回 Spring 的监听器集合；存在有效父 Span 时，返回保持原顺序的轻量集合视图，由监听器包装器在回调时创建/结束 Listener Span。包装器缓存按监听器弱身份引用，包装器本身只弱引用业务监听器，避免静态缓存延长应用上下文生命周期。

该路径保留 active-only 下的发布 Span、普通监听器 Span、事务分发 Span（按原开关）以及异常标记。默认 `TRACE_ONLY_ACTIVE=false` 的完整追踪路径不变。需要通过完整 Spring 矩阵、Agent Smoke 和离线基准确认不同版本的继承方法增强、异步上下文、异常处理、事务监听器及监听器过滤行为。若某个自定义 Multicaster 不匹配 SimpleApplicationEventMulticaster，则不走此优化路径。
