# ThreadPool Monitor 插件

V1 只读监控 Spring ThreadPoolTaskExecutor，包括手动初始化实例和 Spring Bean。增强 createQueue 和 initializeExecutor，在初始化成功后注册指标，不增强 JDK 类、execute、submit、拒绝处理器及任务装饰器。不创建 Span、不包装任务、不修改 MDC 或上下文传播。

官方 Agent Meter 上报周期使用原生 getter 读取底层执行器，注册官方 thread_pool 指标，pool_name=spring:<threadNamePrefix>，metric_type 包含 active_size、core_pool_size、max_pool_size、pool_size、largest_pool_size、queue_size、task_count、completed_task_count、queue_capacity。原生 getter 为近似值，部分会短暂获取 JDK 锁。queue_capacity 使用标准队列创建时的容量。直接移交队列为 0，无界或无法确认容量的自定义队列为 -1；不可用或已回收的线程池也返回 -1。任务数为原生累计值，不是准确提交/拒绝次数，CallerRuns 不计入底层线程池统计。

同一拥有者重复初始化时只更新弱引用，不重复注册 Gauge；不同存活线程池同名前缀时告警并跳过，建议使用不同名称。spring: 命名空间减少与官方 Tomcat/Dubbo 名称冲突。默认每个插件类加载器生命周期最多 32 个不同标签（288 个 Gauge），通过 plugin.springthreadpool.max_pools 设置（0～128，0 不注册）；仍受官方 Meter 限制，失效标签数量也有上限。多应用类加载器使用相同名称仍是限制。

大线程池可通过 `plugin.springthreadpool.collect_worker_counts=false` 跳过 active_size、task_count、completed_task_count 三项，保留另外六项。上述三个 JDK getter 会在池锁下遍历工作线程。

不在任务执行热路径加入代码。注册及周期 getter 并非零开销，必要时压测。真实 Agent 测试验证 Gauge、重复初始化、原任务装饰器、CallerRunsPolicy 及启用官方 JDK 插件后的原有链路传播。

## 配置

参见 [config/agent.config](../config/agent.config) 环境变量映射。plugin.springthreadpool.active=false 仅禁用本插件指标。包含/排除匹配原始 threadNamePrefix 的前缀（不含 spring:），排除优先。上限指每个类加载器生命周期不同名称数量，而非工作线程数量。不修改官方指标或异步传播。

## OAP 与 UI

OAP 原生 threadpool.yaml 规则将 thread_pool 映射为 meter_thread_pool。若规则已启用且现有仪表盘查询全部标签，无需新增 MAL 或修改 UI。请在实际 OAP 中验证，这不代表已完成实际 UI 联调。启用 Agent 原生 Meter 上报，可通过 Demo 的 load/status 接口手动检查。

V1 不提供通用 JDK 增强、排队/执行耗时直方图或拒绝钩子。
