# SkyWalking Extensions

Independent extensions for Apache SkyWalking, focused on asynchronous business tracing, executor observability and large trace readability.

| Module | Status |
| --- | --- |
| Spring Event Plugin | Initial implementation; runtime compatibility unverified |
| ThreadPool Monitor Plugin | Initial Spring executor implementation; see [scope and configuration](docs/threadpool-monitor.md) |
| Span Grouping | Initial read-only trace viewer; see [usage](ui/span-grouping/README.md) |

See [design and acceptance criteria](docs/design.md).

## Build

Requirements: JDK 8+, Maven 3.9+, Bash, curl, tar and sha512sum.

```bash
bash scripts/build.sh
# Test an upgrade without changing the default:
SW_AGENT_VERSION=9.7.0 bash scripts/build.sh
```

The default Java Agent version lives in the root `pom.xml`. The script downloads the corresponding official binary distribution, checks its SHA-512, and installs the exact Agent JAR under a local Maven coordinate with provided scope. This avoids relying on upstream publishing Agent Core to Maven Central. The plugin compiles against the Agent's already-relocated Byte Buddy API; it does not bundle the Agent.

For offline Agent preparation, set `SW_AGENT_HOME` to an extracted distribution and `SW_AGENT_VERSION` to its actual version. The caller must verify that supplied distribution/version; Maven dependencies still need to be available.

CI builds with JDK 8 and 17 and runs a separate JVM smoke test with the actual Agent, checking synchronous/asynchronous trace context and listener exception behavior (no OAP required). The manual compatibility workflow accepts a candidate Agent version. Upgrade the default only after compilation, tests and runtime verification. Matching the build and deployment Agent versions is required; binary compatibility is not assumed.

## Spring Event Plugin

Copy the matching JAR from `plugins/spring-event/target/` into the official Agent's `plugins/` directory, then restart the application. Remove the JAR and restart to disable. For async events also enable the official JDK threadpool plugin; no second context propagation implementation is included.

Initial implementation targets Spring 5.3's SimpleApplicationEventMulticaster. It creates dispatch and listener Local spans, records event type and listener identity, and does not serialize event objects. Other multicaster implementations, deferred transactional listeners and additional Spring versions require validation. No OAP changes are intended.

## Manual test demo

See [demo/README.md](demo/README.md). Set the OAP gRPC address in `demo/agent.yml`, then run `bash demo/run.sh` to exercise events, executor load and repeated spans in your own OAP. CI tests demo endpoints without OAP. Set query-url to the OAP HTTP GraphQL URL for the independent viewer at /trace-viewer/index.html. Node.js is only needed to run UI unit tests, not to build or run the demo.

## Compatibility targets

Java 8+, Spring Boot 2, Java Agent 9.6.0 initially; OAP 10.4.0 and 11.1.0 with Elasticsearch or BanyanDB. These are targets, not verified compatibility claims.

Independent modules, minimal dependencies, no application source changes, no Agent/OAP core changes without explicit justification. This project is not an official Apache SkyWalking distribution.

License: [Apache-2.0](LICENSE).
