# V1 设计约定

当前状态：Spring Event、只读 Spring ThreadPool Monitor 已实现，处于评审阶段；Span Grouping 已集成 Horizon HTTP 扩展。维护规范见 [AGENTS.md](../AGENTS.md)。

## 1. Spring Event 插件

目标：在通用执行器 Wrapper Span 之外，展示有意义的事件及监听器信息。

- 目标支持 Spring Framework 5.x 至最新稳定分支的命令式应用事件、Payload 事件、ApplicationListener 和 @EventListener，验证同步、异步、嵌套分发。
- 对照 AbstractApplicationContext.publishEvent、SimpleApplicationEventMulticaster.multicastEvent/invokeListener、ApplicationListenerMethodAdapter.doInvoke 源码选择最少且不重复的增强点。
- 记录稳定事件类型、监听器类/方法、耗时及异常，不采集事件载荷。区分新旧版本事务监听器分发与后续 processEvent 回调，不改变事务状态或强制执行事件。条件不成立时可能跳过实际方法；Spring 5 全局异步 multicaster 可能丢失线程绑定事务状态，由应用配置处理。
- 从适配器构造参数提取注解及编程式监听器身份，通过 EnhancedInstance 保存；借助公开 Spring API 解析桥接方法及旧版合并事务注解。不访问私有字段、不修改可访问性、不使用实例 Map、不增加 Span。DynamicField 缺失或冲突时降级为框架适配器身份（可能被默认过滤）。新版可变的编程式事务阶段通过公开接口读取。
- 复用官方 spring-annotation（普通事件）及 spring-tx（事务事件）组件 ID，保持 Local 类型与未指定 Layer。事件及监听器过滤独立，只抑制 Span，不改变回调或官方执行器包装。
- 复用官方线程池上下文传播，不添加第二层包装或替换应用执行器。
- 遵守现有采样、Span 上限及生命周期，避免上下文泄漏、重复监听 Span、改变异常行为。
- 默认无活跃父上下文的事件可能形成独立 Trace；trace_only_active=true 要求已有 Agent 上下文，不覆盖原生采样。事务 dispatch Span 默认关闭，在事务总开关下单独启用。不伪造父引用；如现有引用无法安全表达，异步监听 Span 不一定是已结束发布 Span 的子节点。

验收：共用 Boot Demo 与真实 Agent 冒烟测试覆盖发布、多监听器、嵌套、异常、命令式事务四阶段、过滤及官方线程池/@Async 传播。官方 JDBC/Redis/HTTP 增强独立。监听方法身份不是任意 Java 调用追踪；条件可能跳过监听器，@Async 的事件 Span 可能仅包含提交过程。完整 OAP 验收仍需手动完成。

## 2. ThreadPool Monitor 插件

V1 只读监控 Spring ThreadPoolTaskExecutor，在 createQueue 时记录标准队列的容量，在 initializeExecutor 成功后注册指标，使用原生 thread_pool Gauge 及 pool_name、metric_type。不增强 JDK、不包装任务、不修改 TaskDecorator、不产生额外 Span、不拦截拒绝、不新增 MAL。处理重复初始化，弱引用和有界标签，保持原有官方传播及业务 MDC/拒绝行为。详见[线程池监控](threadpool-monitor.md)。

验收：真实 Agent 测试验证原生 Gauge、重复初始化、饱和、原任务装饰器、CallerRunsPolicy 与链路传播。

## 3. 增强配置生成器

独立纯 Go 离线 CLI：使用 Class 文件元数据及 ZIP 读取器扫描业务字节码，不执行 JVM 指令；仅根据 YAML 生成官方 Spring Annotation/Customize Enhance 规则，不读取 Agent 配置或其他插件状态，不新增运行时增强。按类独占分配官方插件，避免同一类被两者重复覆盖。方法级排除、标签等使用精确规则。数据采集默认关闭。

部署环境固定，默认增强生成命令仅简化上述两个官方插件的原生配置，不承担全局插件冲突分析、配置漂移检测或运行时管理，不扩展官方插件的运行时能力。手写官方原生配置无需使用生成器。

验收：规则单测、真实 Agent Demo HTTP 验证；OAP 完整链路与生产开销仍需验证。详见[生成器指南](enhance-generator.md)。

独立 plugins 子命令按业务 JAR/WAR、POM、Maven/Gradle 已解析依赖及 Java import 提供保守插件选择，保留未识别和公共插件，不修改官方 Agent 或原目录；使用新挂载目录，默认不启用可选/Bootstrap 插件。详见[插件选择器](plugin-selector.md)。

## 4. Span Grouping

已由 Horizon HTTP 扩展实现，独立原型已退役。正式分组逻辑位于 `ui/horizon/frontend/http-traces/shared/timeline.ts`，通过官方瀑布组件展示，保持原始 Span 和父子层级。组件、线程与 SQL 子树折叠的现行规则及验证边界见 [Horizon 扩展说明](../ui/horizon/README.md)。不修改 Agent、OAP、存储、采样或 Trace 协议。

### Span 上限

SW_AGENT_SPAN_LIMIT 限制单个 Segment 的 Span 数，而非整个分布式 Trace。UI 折叠在采集后发生，不能恢复采样或上限丢弃的 Span。数量只代表已观测数据；存在可靠元数据时显示截断/不完整警告，否则完整性未知。不能将折叠数量视为全部实际调用次数。

后续研究（不属于 V1）：Agent 端对超限操作的有界计数；评估真实 Span 压缩前，须验证对 OAP 指标、错误、拓扑、耗时、引用和协议兼容性的影响。

验收：用相同 Trace 样例比较分组前后视图；所有存储 Span 可访问，错误和嵌套节点可见，多 Segment 下聚合结果确定；测试截断及不完整链路。

## 交付顺序

1. Spring Event 插件。
2. ThreadPool Monitor 插件。
3. 增强配置生成器。
4. Horizon HTTP 扩展（包含 Span Grouping）。

目标：Java 8 兼容插件、Boot 2.3/JDK 8 与 Boot 3.5/JDK 21、代表性 Spring 5.x 至最新稳定版本、初始 Agent 9.6.0、OAP 10.4.0/11.1.0。以验证为准，不假设兼容。Agent 升级测试在范围内；HTTP 载荷采集、业务状态码、任意动态增强及 Agent 端 Span 压缩不在范围内。

只按需增加构建设施和测试。使用合成示例，不提交私有业务代码、数据、凭据或生产标识。

正式版本通过 Git 标签触发自动发布；生成器可独立发布，完整项目必须包含两个插件，重大变更在合并或发布前通过兼容性矩阵；Tag 不重复执行测试。详见[发布指南](release.md)。


### 性能优先的增强边界

Agent 9.6.0 标准 V2 插件 SPI 以 Byte Buddy `MethodDelegation` 实现前置、后置和异常处理，并非 Byte Buddy 原生 `Advice`。参见 [ClassEnhancePluginDefineV2](https://github.com/apache/skywalking-java/blob/v9.6.0/apm-sniffer/apm-agent-core/src/main/java/org/apache/skywalking/apm/agent/core/plugin/interceptor/enhance/v2/ClassEnhancePluginDefineV2.java) 和 [InstMethodsInterV2](https://github.com/apache/skywalking-java/blob/v9.6.0/apm-sniffer/apm-agent-core/src/main/java/org/apache/skywalking/apm/agent/core/plugin/interceptor/enhance/v2/InstMethodsInterV2.java)。仅在拦截器内 return 无法消除通用参数、调用上下文及计时成本。启动阶段根据原有开关选择发布、分发、事务和构造增强点，不改插件定义名称；完整追踪缓存按类或适配器实例稳定的操作名和过滤结果，标准 PayloadApplicationEvent 使用公共 getter。事务阶段仍按现有语义读取。

不修改 Agent Core，也不将未经真实 Agent 验证的原生 Advice 注入主线。若后续独立原型能验证可见性、异常安全、官方插件共存和 JDK 8/21，再考虑是否有足够收益。历史压测报告保留原始测量提交，不视为本次优化的验证结果。

补充：保留标准 MethodDelegation，不在事件插件检测或去重 Customize Enhance（两者观测边界不同）。已有 IgnoredTracerContext（Agent 9.6.0 getSpanId=-1）提前退出；首次返回 NoopSpan 时仍配对 stop，不自行改变采样或 Span 限制。固定 tag key 复用官方 Tags，事务阶段通过版本专用公共 API 读取，不缓存可变阶段值。事务 processEvent 增强匹配具体事务适配器，须由完整 Spring 兼容矩阵验证继承方法及 fallback。普通事件分发先由 Spring 筛选事件类型，条件注解在适配器内判断；不重复计算 SpEL、不预枚举未命中监听器、不将分发尝试误称为实际业务执行。若需仅记录实际调用，应单独验证 doInvoke 边界及事件类型、嵌套、异步和无参监听器语义，不贸然增加每次分发的额外增强。

### 版本专用增强

公共 spring-event-plugin 保留普通事件、配置、元数据、Span 生命周期；旧事务适配器和 5.3+ 事务适配器各自独立 JAR。增强定义以字符串静态绑定专用 interceptor，现代版本使用 TransactionalApplicationListener Witness 与直接 getter；旧版本通过构造参数和公开合并注解获取阶段。三者同时安装，保持原插件 ID（包括跨 JAR 同名定义），不重复增强普通事件。新版编程式监听器的可变阶段通过构造时保存的公共 getter 函数读取，注解事务阶段从固定注解读取；元数据冲突时安全降级。普通插件不加载新版事务接口。所有产物编译 Java 8 字节码，现代事务模块固定编译依赖 Spring 5.3.31（provided），不向 JAR 打包 Spring。完整矩阵验证实际运行框架 API。
