# ThreadPool Monitor Plugin

V1 targets Spring Framework 5 ThreadPoolTaskExecutor (including explicitly supplied CompletableFuture executors). It uses the existing Spring TaskDecorator hook and native Agent Meter API. It does not instrument JDK execute/submit alongside the official threadpool plugin, add spans or reimplement propagation.

Stable pool label: thread name prefix. Maximum 128 distinct labels per plugin classloader; duplicate live prefixes are skipped. Use distinct names for business pools. Gauges hold weak executor references. Queue capacity -1 represents unbounded or unavailable. Submission counts are decorated attempts; finished counts include executions returning or throwing (including a cancelled FutureTask whose run returns). Rejections count exceptions propagated by Spring execute/submit; silent discard and CallerRunsPolicy are not counted as rejection. Queue time is measured from decoration to actual execution (includes submission overhead). Histograms use millisecond buckets. Existing TaskDecorator is chained; task identity can change as with normal Spring decoration, so custom queue/handler behavior needs validation. Plain JDK pools, exact silent rejection accounting, live span tags and multi-classloader label collisions remain follow-up work.

## OAP

Copy config/oap/meter-analyzer-config/extension-threadpool.yaml into OAP config/meter-analyzer-config and append extension-threadpool to the existing SW_METER_ANALYZER_ACTIVE_FILES list. Do not replace other entries. Restart OAP after checking configuration compatibility. Ensure Agent Meter reporting is enabled. The included MAL rules are a candidate configuration, not yet validated on a running OAP. Use Horizon custom metrics with pool_name and metric_type labels.

The demo /demo/threadpool/load and /status exercise a two-worker pool with four queue slots. This module is independent from Spring Event.
