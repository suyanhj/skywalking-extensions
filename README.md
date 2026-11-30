# SkyWalking Extensions

Independent extensions for Apache SkyWalking, focused on asynchronous business tracing, executor observability and large trace readability.

| Module | Status |
| --- | --- |
| Spring Event Plugin | Standard imperative events; see actual-Agent CI for verified versions |
| ThreadPool Monitor Plugin | Read-only Spring executor gauges using native thread_pool |
| Span Grouping | Deferred; prototype retained, not shipped in the demo |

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

CI targets Boot 2.3/JDK 8, Boot 2.7/JDK 8 and 17, and Boot 3.5/JDK 21 and runs a separate JVM smoke test with the actual Agent, checking synchronous/asynchronous trace context and listener exception behavior (no OAP required). The manual compatibility workflow accepts a candidate Agent version. Upgrade the default only after compilation, tests and runtime verification. Matching the build and deployment Agent versions is required; binary compatibility is not assumed.

## Spring Event Plugin

Copy the matching JAR from `plugins/spring-event/target/` into the official Agent's `plugins/` directory, then restart the application. Remove the JAR and restart to disable. For async events also enable the official JDK threadpool plugin; no second context propagation implementation is included.

Targets Spring 5.x through the latest stable Spring Framework standard SimpleApplicationEventMulticaster; consult CI for verified versions. It creates dispatch and listener Local spans, records event type and listener identity, and does not serialize event objects. Legacy (5.0–5.2) and modern (5.3+) transactional listener dispatch and actual process callbacks are distinguished. Other multicaster implementations, asynchronous transactional semantics and additional Spring versions require validation. No OAP changes are intended.

### Event configuration

Optional settings in the Agent's agent.config (or -Dskywalking.<key>=<value>):

```properties
plugin.springevent.active=true
plugin.springevent.trace_publish=true
plugin.springevent.trace_listener=true
plugin.springevent.trace_transactional=true
plugin.springevent.include_packages=
plugin.springevent.exclude_packages=org.springframework.
```

The package filter applies to the resolved event/payload class name; exclusions win. Framework lifecycle events are excluded by default. Empty exclude value removes that default. Restart to apply. To use environment variables, add e.g. `plugin.springevent.include_packages=${SW_EXTENSION_EVENT_INCLUDE:}` to agent.config. The plugin does not add separate async propagation or promise the actual business-method execution time for @Async; the official plugins handle async context.

## Manual test demo

See [demo/README.md](demo/README.md). Set the OAP gRPC address in `demo/agent.yml`, then run `bash demo/run.sh` to exercise events, executor load and repeated spans in your own OAP. CI tests demo endpoints without OAP. No extra UI or Node runtime is needed.

## Framework versions

In addition to the Boot integration matrix, CI tests representative releases of each Spring Framework minor branch from 5.0 through 7.1 (including the existing Boot 3.5 / Spring 6.2 case). To test a new framework release without changing the Demo BOM:

```bash
export SPRING_VERSION=7.1.0
bash scripts/build.sh -pl plugins/spring-event,plugins/threadpool-monitor -Dspring.version="$SPRING_VERSION"
bash scripts/smoke-test.sh
```

Use a supported JDK. Framework-only cases test standard imperative events and read-only meters, not full Boot 4 or reactive transaction compatibility. New release branches should be added after checking upstream signatures. See [AGENTS.md](AGENTS.md) for maintenance policy.

The root POM defines all supported Spring/Boot pairs. Default: Boot 2.3.12.RELEASE / Spring 5.2.15.RELEASE. Switch with `bash scripts/build.sh -Pboot-2.7` or `-Pboot-3.5`; use JDK 21 for the latter. The two plugins remain single Java 8-targeted JARs per Agent version, not per Boot version. The demo selects a profile with `bash demo/run.sh --boot=3.5`. See CI results before claiming compatibility.

## Compatibility targets

Java 8-compatible plugins, Boot 2.3/2.7/3.5 and representative Spring 5.x–7.1, Java Agent 9.6.0 initially; OAP 10.4.0 and 11.1.0 with Elasticsearch or BanyanDB. These are targets, not verified compatibility claims.

Independent modules, minimal dependencies, no application source changes, no Agent/OAP core changes without explicit justification. This project is not an official Apache SkyWalking distribution.

License: [Apache-2.0](LICENSE).
