# V1 design agreement

Status: Spring Event initial implementation is under review; the other modules remain planned.

## 1. Spring Event Plugin

Goal: show meaningful event and listener spans rather than only generic executor wrapper spans.

- Support Spring Framework 5 application events, payload events, ApplicationListener and @EventListener; validate synchronous, asynchronous and nested dispatch.
- Evaluate AbstractApplicationContext.publishEvent, SimpleApplicationEventMulticaster.multicastEvent/invokeListener and ApplicationListenerMethodAdapter.doInvoke. Choose the smallest non-duplicating interception set after reviewing source.
- Capture stable event type, listener class/method, execution duration and exceptions; do not capture event payloads by default.
- Reuse upstream threadpool context propagation; do not add a second wrapper or replace application executors.
- Respect existing sampling, span limits and lifecycle. No context leaks, duplicate listener spans or changed exception behavior.
- Events without an active parent may be independent traces; do not fabricate a parent. An asynchronous listener need not be a child of a completed publish span if the existing references cannot support that safely.

Acceptance: a minimal Spring Boot 2 app demonstrates a published event, multiple listeners, nested events and Redis/JDBC calls under the appropriate listener context. Verify exception and no-listener scenarios and compatibility with the upstream threadpool plugin.

## 2. ThreadPool Monitor Plugin

Goal: expose executor saturation and distinguish queue delay from execution latency.

- Support standard ThreadPoolExecutor, Spring ThreadPoolTaskExecutor and compatible wrappers/subclasses; validate explicit-executor CompletableFuture tasks.
- Discover and name pools using stable bean name or thread name prefix, not per-thread names or object IDs as unbounded metric labels.
- Collect core/max/current/active threads, queue depth/capacity where meaningful, submitted/completed/rejected tasks, queue delay and execution time. Use monotonic elapsed time and bounded histograms for percentiles.
- Use SkyWalking Meter API; provide MAL and dashboard examples only where required. Do not invent metric names already supplied by upstream; review existing meters first.
- Reuse existing task spans where feasible for queue/execution tags; avoid creating extra spans per task.
- Handle rejection policies, caller-runs, cancellation, unbounded queues, shutdown, pool recreation and task reuse without changing business behavior. Do not retain task or executor references indefinitely.
- Distinguish aggregate metrics (not dependent on a recorded trace) from sampled trace detail.

Acceptance: a small executor workload exercises queueing, saturation, completion, rejection and shutdown; metrics match observed behavior and existing trace propagation remains intact.

## 3. Span Grouping

Goal: ARMS-style expandable groups of repeated sibling spans in large traces. V1 is a presentation/analysis feature, not an Agent plugin.

- Group only spans under the same resolved logical parent, using service, instance, component, operation name, span type and peer. Keep ambiguous or missing-parent spans separate.
- Initially group consecutive matching siblings in original display order; never group across a different parent. Preserve cross-segment references, original IDs, children and timestamps.
- Keep error spans visible separately. Display count, cumulative duration, min/max and optionally average; cumulative durations are not critical-path latency.
- Allow expanding every stored member and disabling grouping to return to the original tree. Preserve search and selection of original spans.
- Evaluate Horizon integration or an independent trace view after inspecting the supported UI version. No commitment to a runtime extension API.
- Do not modify Agent, OAP, storage, sampling, or the trace protocol for V1.

### Span limit

SW_AGENT_SPAN_LIMIT limits spans per segment, not per entire distributed trace. UI folding occurs after collection and cannot recover spans dropped by this limit or sampling. Counts represent observed spans only; show a truncation/incomplete warning when reliable metadata exists; otherwise completeness is unknown. Do not imply a folded group counts all executed operations.

Future research (not V1): bounded agent-side counts for operations beyond the limit; only evaluate true span compression after verifying its effect on OAP metrics, errors, topology, timing, references and protocol compatibility.

Acceptance: compare grouped and ungrouped views using the same trace fixture; every stored span remains accessible, errors and nested children remain visible, and aggregation is deterministic even for multiple segments. Test truncated and incomplete traces.

## Delivery order

1. Spring Event Plugin.
2. ThreadPool Monitor Plugin.
3. Span Grouping.

Compatibility targets: Java 8 / Spring Boot 2 initially; Agent 9.6.0; OAP 10.4.0 and 11.1.0; ES and BanyanDB. Validate rather than assume compatibility. Upgrade support, HTTP payload capture, business status codes, dynamic instrumentation and agent-side span compression are out of scope.

Implementation has started for Spring Event only; add build infrastructure and tests as needed. Use synthetic examples; do not commit private business code, data, credentials or production identifiers.
