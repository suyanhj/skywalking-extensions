# Manual plugin demo

This is a local-only Spring Boot 2.7 / Java 8+ service. No Redis, MySQL or additional service is needed. It is not a production application.

1. Edit `demo/agent.yml`: set `oap` to the OAP gRPC address (host:11800, not GraphQL port 12800).
2. Run from the repository root: `bash demo/run.sh`. The script builds the project, copies the matching official Agent into demo/target, and loads the built extension(s) and official threadpool plugin. It reads the flat YAML scalars before the JVM starts; do not add nested keys, inline comments or multiline values to this file.
3. Open http://127.0.0.1:18080/demo for the endpoint list. The service binds to localhost by default. Spring Boot options may be passed to run.sh, e.g. --server.port=18081.
4. Trigger a case and use the returned traceId or service skywalking-extension-demo in your own OAP/Horizon. Allow time for Agent registration and segment ingestion. OAP sampling can discard the traces; set 100% sampling for this test service if necessary.

```bash
curl -X POST http://127.0.0.1:18080/demo/events/sync
curl -X POST http://127.0.0.1:18080/demo/events/async
curl -X POST http://127.0.0.1:18080/demo/events/nested
curl -X POST http://127.0.0.1:18080/demo/events/error
curl -X POST http://127.0.0.1:18080/demo/events/empty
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
| load | 2 workers + 4 queue slots; excess submissions can reject; inspect queue and completion. Event delivery uses a separate DemoEvent- pool to avoid affecting lifecycle events |
| repeat 100 | many consecutive Demo/repeated spans, one optional Demo/failure error; future grouping can collapse them |
| repeat 600 | with span limit 500, some spans are not recorded; callsExecuted is ground truth, not the number stored |

The demo generates workloads and loads the built ThreadPool Monitor plugin. Install the [OAP meter rules](../docs/threadpool-monitor.md) to query its custom metrics. For Span Grouping set query-url in agent.yml (OAP HTTP GraphQL, normally 12800/graphql), open http://127.0.0.1:18080/trace-viewer/index.html and paste a returned Trace ID. The independent viewer is included in the demo JAR; no npm install is needed. DemoWork uses toolkit @Trace to create deterministic synthetic spans; this is not a dependency of the extension plugins. CI exercises the demo endpoints without OAP, checks the plugins with a real Agent separately, and tests grouping in Node. Manual OAP validation is a separate step.

To compare with/without extensions, use a matching Agent directly with the built demo jar and equivalent Agent environment variables. For an Agent upgrade, set SW_AGENT_VERSION before run.sh; SW_AGENT_HOME can select an existing matching distribution. Environment variables override the corresponding demo YAML values.
