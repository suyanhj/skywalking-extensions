# V1 design agreement

Status: Spring Event and read-only Spring ThreadPool Monitor are implemented and under review. Span Grouping is deferred. Follow [AGENTS.md](../AGENTS.md) for maintenance policy.

## 1. Spring Event Plugin

Goal: show meaningful event and listener spans rather than only generic executor wrapper spans.

- Support Spring Framework 5.x through the latest stable branch for imperative application events, payload events, ApplicationListener and @EventListener; validate synchronous, asynchronous and nested dispatch.
- Evaluate AbstractApplicationContext.publishEvent, SimpleApplicationEventMulticaster.multicastEvent/invokeListener and ApplicationListenerMethodAdapter.doInvoke. Choose the smallest non-duplicating interception set after reviewing source.
- Capture stable event type, listener class/method, execution duration and exceptions; do not capture event payloads by default. Distinguish legacy and modern transactional listener dispatch from the later processEvent callback; never change transaction state or force an event to execute. Conditions may skip the method during processing. A global asynchronous multicaster can lose thread-bound transaction state in Spring 5; application configuration must handle that separately.
- Capture annotated and programmatic listener identities from adapter constructor arguments using EnhancedInstance metadata; resolve bridge methods and legacy merged transaction annotations via public Spring APIs. No private fields, accessibility overrides, per-instance maps, or extra spans. A missing/conflicting dynamic field falls back to the framework adapter identity (possibly excluded by default filters). Modern mutable programmatic transaction phases use the public interface.
- Use existing official component IDs spring-annotation (ordinary) and spring-tx (transactional); keep Local type and unspecified layer. Independent event and resolved listener filters suppress spans only, not callbacks or official executor wrappers.
- Reuse upstream threadpool context propagation; do not add a second wrapper or replace application executors.
- Respect existing sampling, span limits and lifecycle. No context leaks, duplicate listener spans or changed exception behavior.
- Events without an active parent may be independent traces by default; trace_only_active=true requires an existing Agent context and does not override native sampling. Transactional dispatch spans are off by default, independently enabled under the transactional master switch. Do not fabricate a parent. An asynchronous listener need not be a child of a completed publish span if the existing references cannot support that safely.

Acceptance: the shared Boot Demo and actual-Agent smoke tests exercise publishing, multiple listeners, nested events, exceptions, all four imperative transaction phases, filters and official threadpool/async propagation. Official JDBC/Redis/HTTP instrumentation remains independent. Method identity is not arbitrary Java call tracing; a condition may skip a listener and @Async may only measure submission at the event span. Full OAP acceptance remains manual.

## 2. ThreadPool Monitor Plugin

V1 is read-only Spring ThreadPoolTaskExecutor monitoring. Instrument only successful initializeExecutor; use native thread_pool gauges with pool_name and metric_type. No JDK instrumentation, task wrapping, TaskDecorator changes, extra spans, rejection interception or custom MAL. Handle repeated initialization and use weak references and bounded labels. Preserve existing official propagation plugin and business MDC/rejection behavior. See [threadpool-monitor.md](threadpool-monitor.md).

Acceptance: actual-Agent tests verify native gauges, repeat initialization, saturation and unchanged task decorator, CallerRunsPolicy and trace propagation.

## 3. Span Grouping

Deferred from V1; retain the prototype for possible future work. Do not ship a separate viewer or modify Horizon. Goal: ARMS-style expandable groups of repeated sibling spans in large traces. V1 is a presentation/analysis feature, not an Agent plugin.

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
3. Span Grouping deferred.

Compatibility targets: Java 8-compatible plugins, Boot 2.3/JDK 8 and Boot 3.5/JDK 21, Spring 5.x through latest stable representative versions, Agent 9.6.0 initially, and OAP 10.4.0/11.1.0. Validate rather than assume compatibility. Agent upgrade testing is in scope; HTTP payload capture, business status codes, arbitrary dynamic instrumentation and agent-side span compression are out of scope.

Add build infrastructure and tests only as needed. Use synthetic examples; do not commit private business code, data, credentials or production identifiers.
