# V1 设计说明

主分支已实现独立生成器，两个插件仍在开发 PR 中。以下插件范围为设计目标，兼容性以实际 CI 与 OAP 验收为准。

## 增强配置生成器

独立纯 Go 离线 CLI，扫描业务 Class 元数据，将 YAML 转换为官方 Spring Annotation 和 Customize Enhance 配置。仅负责匹配、转换与生成，不读取 Agent 状态，不新增运行时插件。官方配置可独立手写。按类独占分配，精确方法签名、排除及显式标量 Tags。部署环境固定，不实现全局冲突检查、配置漂移或运行时管理。详见[使用指南](enhance-generator.md)。

## Spring Event

目标：记录 Spring 应用事件及监听器 Local Span，覆盖命令式事务、同步、异步、嵌套及异常。复用官方异步上下文，不重复包装线程池；不记录事件载荷，不伪造父引用。验证真实 Agent、Demo 及 OAP。

## ThreadPool Monitor

目标：以官方 Meter API 提供自定义 Spring ThreadPoolTaskExecutor 的只读线程池指标，限制标签基数，避免长期保留对象。保持原始任务及装饰器行为，不重复上下文传播。真实 Agent 验证指标与业务行为。

## Span Grouping

暂缓。仅显示层对同一父节点下的重复 Span 分组，保留原始数据、错误、引用与时间信息；不能恢复因采样或 Span 上限丢弃的数据。不修改 Agent、OAP 或协议。

## 验收与发布

Java 插件目标 Java 8+、初始 Agent 9.6.0、Spring 5.x 至代表性新版。实际兼容性以验证为准。生成器无运行时依赖。正式完整发布执行全部九项 Java 兼容性任务与 Go 测试。见[发布指南](release.md)。
