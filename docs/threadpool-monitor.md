# ThreadPool Monitor Plugin

V1 is read-only and targets Spring ThreadPoolTaskExecutor, including manually initialized instances and Spring beans. It instruments only successful initializeExecutor calls, not JDK classes, execute, submit, rejection handlers or task decorators. It creates no spans or task wrappers and does not change MDC or context propagation.

The official Agent Meter report cycle reads the underlying executor using native getters. It registers the official thread_pool meter with pool_name=spring:<threadNamePrefix> and metric_type=active_size, core_pool_size, max_pool_size, pool_size, largest_pool_size, queue_size, task_count, completed_task_count, queue_capacity. Native getters are approximate and some take brief JDK locks. queue_capacity is -1 for unbounded queues; -1 also denotes an unavailable/collected pool. Task counts are native cumulative counts, not exact submission/rejection counts; CallerRuns is not included by the underlying pool.

Repeated initialization of the same owner updates weak references without registering a second set of gauges. Distinct live pools with the same prefix are skipped with a warning; use distinct names. The spring: namespace reduces collisions with official Tomcat/Dubbo names. By default at most 32 distinct lifetime labels per plugin classloader (288 gauges); configure plugin.springthreadpool.max_pools (0–128, 0 registers none); official Agent meter limits still apply and dead labels remain bounded. Multiple application classloaders using the same names remain a limitation.

No added code in the task execution hot path. Registration and periodic getter calls are not zero-cost; benchmark if necessary. The actual-Agent test checks gauges, repeat initialization, existing task decorator, CallerRunsPolicy and original trace propagation with the official JDK plugin enabled.

## Configuration

See ../config/agent.config for environment mappings. Set plugin.springthreadpool.active=false to disable only our metrics. Include/exclude names match prefixes of the original threadNamePrefix (not spring:); exclusions win. Limits are lifetime distinct names per classloader, not worker counts. No changes to official metrics or async propagation.

## OAP/UI

The native OAP threadpool.yaml rule maps thread_pool to meter_thread_pool. If that rule is enabled and the existing dashboard queries all labels, no new MAL or UI modifications are needed. Verify in your OAP; this is not a claim of live UI validation. Enable the Agent's native Meter reporting. The demo's load/status endpoints can be used for manual verification.

No generic JDK instrumentation, queue/execute latency histograms or rejection hooks in V1.
