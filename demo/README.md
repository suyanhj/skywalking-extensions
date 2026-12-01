# Manual plugin demo

This is a local-only Spring Boot 2.3 / Java 8+ (default) service. No Redis, MySQL or additional service is needed. It is not a production application.

1. Edit `demo/agent.yml`: set `oap` to the OAP gRPC address (host:11800, not GraphQL port 12800).
2. Run from the repository root: `bash scripts/build.sh -DskipTests` (Boot 2.3), then `bash scripts/start.sh`. If already built, only run `start.sh`; it never invokes Maven. Build with `-Pboot-2.7` or `-Pboot-3.5` for a different Boot version (JDK 21 for 3.5). The launcher uses the last built Demo JAR, refreshes the disposable Agent under demo/target, and requires both matching extension JARs and the official threadpool plugin. It reads the flat YAML scalars before the JVM starts; do not add nested keys, inline comments or multiline values to this file. To rebuild just the Demo, use `bash scripts/build.sh -pl demo` with the desired Boot profile.
3. Open http://127.0.0.1:18080/demo for the endpoint list. The service binds to localhost by default. Spring Boot options may be passed to start.sh, e.g. --server.port=18081.
4. Trigger a case and use the returned traceId or service skywalking-extension-demo in your own OAP/Horizon. Allow time for Agent registration and segment ingestion. OAP sampling can discard the traces; set 100% sampling for this test service if necessary.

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

| Case | Expected observation |
| --- | --- |
| sync / async | dispatch and listener spans; async has original executor wrapper and propagated trace ID |
| nested | parent event publishes child event; inspect their relationship |
| error / empty | listener error span / dispatch without listener; no context leaks |
| transactional | isolated synchronous context; synthetic Spring synchronization, no database; commit: BEFORE_COMMIT, AFTER_COMMIT, AFTER_COMPLETION; rollback: AFTER_ROLLBACK, AFTER_COMPLETION; publish and actual process spans differ; transaction dispatch is off by default (enable SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH=true to inspect registration attempts with the current template, or use the corresponding JVM property) |
| payload | actual payload class, annotated sync/async method; false condition skips business method (dispatch span may remain) |
| load | 2 workers + 4 queue slots; excess submissions can reject; inspect queue and completion. Event delivery uses a separate DemoEvent- pool to avoid affecting lifecycle events |
| repeat 100 | many consecutive Demo/repeated spans, one optional Demo/failure error; future grouping can collapse them |
| repeat 600 | with span limit 500, some spans are not recorded; callsExecuted is ground truth, not the number stored |

The demo loads the read-only ThreadPool Monitor plugin. Inspect native meter_thread_pool in OAP/Horizon; no additional MAL rule is required if the official threadpool rule is enabled. Span Grouping is deferred; repeat endpoints remain useful for inspecting the raw trace and span limit. CI exercises demo endpoints without an Agent, actual Agent plugin behavior, and the same HTTP callbacks in a real-Agent Demo process without OAP. Manual OAP validation is separate.

To compare with/without extensions, use a matching Agent directly with the built demo jar and equivalent Agent environment variables. For an Agent upgrade, export SW_AGENT_VERSION before building and starting; SW_AGENT_HOME can select an existing matching distribution. Use the same Agent settings for both commands. Environment variables override the corresponding demo YAML values.

## Generated business tracing

Run `DEMO_ENHANCE=true bash scripts/start.sh` after building all four JARs, then `curl http://127.0.0.1:18080/demo/business`. Run `bash scripts/generate-enhance.sh` to generate Demo rules independently, or add `--dry-run` to preview. It prepares a temporary Demo Agent from the same source as start.sh; the YAML contains no duplicated Event settings. Rules in `config/enhance.yml` exercise both official plugins without adding Trace annotations to the business methods. See [generator guide](../docs/enhance-generator.md).

## Application logs in OAP

The Demo uses the official version-aligned Logback toolkit, not a custom Agent plugin. `log-report: true` (default) in `demo/agent.yml` selects the bundled gRPC appender with console logging retained. Set it to false or run `DEMO_LOG_REPORT=false bash scripts/start.sh` for console-only logging; an explicitly supplied `LOGGING_CONFIG` or Spring Boot logging.config overrides the default. The same OAP gRPC address is used for logs, traces and metrics. No Agent configuration change is required for the default reporter.

Call `POST /demo/events/async` for an INFO message ("Synthetic event listener"), and `POST /demo/events/error` for the synthetic WARN and stack trace. In OAP/Horizon Logs, select the Demo service and search for the messages; compare the INFO record's trace ID with the endpoint response. The WARN may be logged after the listener span ends. Startup logs need not have a trace ID. OAP must accept and store native logs. CI checks appender startup and Demo HTTP behavior without an OAP; actual log delivery and correlation require manual OAP validation. The reporter is not a durable log spool.

## Compare actual trace IDs

Event endpoints return the request traceId, callbacks (eventType, listener, thread and traceId), and traceMatched. true means all observed callbacks had the same nonempty real ID; false means a callback has a missing or different ID despite a valid request ID; null means no callback or unavailable request tracing (including running without Agent). Check completed and callback counts separately. The five event modes use fixed HTTP routes so the Endpoint identifies the case (e.g. POST:/demo/events/async). Event Local spans use spring-annotation or spring-tx, with an unspecified layer and no peer. Listener identities are captured from adapter constructors, not private fields. If metadata cannot be captured, the framework identity is used and may be excluded by the default filters. Default listener filtering skips resolved org.springframework.* listeners; official JDK wrapper segments may still appear. Query the trace in Horizon to verify span names, errors and cross-segment references; equal IDs alone do not prove all spans were stored. The sync case uses a method reference for its second listener, so its span name may be a synthetic class; the payload endpoint exercises a real annotated method.

Threadpool status returns the nine native metric names for comparison to meter_thread_pool. Keep the load active across at least one Agent/OAP reporting interval when testing gauges. The Boot CI matrix uses Python 3 for HTTP assertions; no Python is needed to run the Demo manually. Internal lifecycle checks (duplicate registration, exact decorator preservation, caller-runs behavior and context cleanup) remain in real-Agent CI; they are not all HTTP endpoints. To check event filters, set JVM properties via JAVA_TOOL_OPTIONS, restart, and compare callbacks to spans. For example -Dskywalking.plugin.springevent.trace_listener=false should suppress listener spans without changing execution. Set SW_PLUGIN_SPRINGEVENT_LISTENER_EXCLUDE_PACKAGES to an empty string to inspect framework listeners too. No UI changes.
