# SkyWalking Extensions

Independent extensions for Apache SkyWalking, focused on asynchronous business tracing, executor observability and large trace readability.

| Module | Status |
| --- | --- |
| Spring Event Plugin | Standard imperative events; see actual-Agent CI for verified versions |
| ThreadPool Monitor Plugin | Read-only Spring executor gauges using native thread_pool |
| Span Grouping | Deferred; prototype retained, not shipped in the demo |

See [design and acceptance criteria](docs/design.md).

## Build

Requirements: JDK 8+, stable Maven 3.9.0 or newer, Bash, curl, tar and sha512sum. The build script checks Maven before any Agent or dependency download; install or upgrade Maven manually if the check fails.

```bash
bash scripts/build.sh                                # all four JARs
bash scripts/build.sh -pl plugins/spring-event       # Spring Event only
bash scripts/build.sh -pl plugins/threadpool-monitor # ThreadPool only
bash scripts/build.sh -pl demo                       # Demo only
bash scripts/build.sh -pl tools/enhance-generator    # Rule generator only
bash scripts/build.sh -pl plugins/spring-event,plugins/threadpool-monitor # both plugins
# Test an upgrade without changing the default:
SW_AGENT_VERSION=9.7.0 bash scripts/build.sh
```

The default Java Agent version lives in the root `pom.xml`. The first build downloads the corresponding official binary distribution, checks Apache's archive SHA-512, records the extracted JAR's SHA-512 and installs the exact Agent JAR under a local Maven coordinate with provided scope. Later builds reuse `.agent/<version>/skywalking-agent` after a local checksum check, without contacting Apache. A missing or damaged cache is downloaded again; caches created before the JAR checksum was introduced are refreshed once. Maven dependencies may still require network access. `mvn clean` does not delete the Agent cache. For quicker local packaging, use `bash scripts/build.sh -DskipTests` (not a substitute for CI). This avoids relying on upstream publishing Agent Core to Maven Central. The plugin compiles against the Agent's already-relocated Byte Buddy API; it does not bundle the Agent.

For offline Agent preparation, set `SW_AGENT_HOME` to an extracted distribution and `SW_AGENT_VERSION` to its actual version. The caller must verify that supplied distribution/version; Maven dependencies still need to be available.

Daily PR/main CI targets Boot 2.3/JDK 8 and Boot 3.5/JDK 21 with actual-Agent, Demo HTTP and configuration regression tests (no OAP required). Manually run Agent plugin compatibility for the full nine-job matrix, optionally selecting a candidate Agent version. Upgrade the default only after compilation, tests and runtime verification. Matching the build and deployment Agent versions is required; binary compatibility is not assumed.

## Spring Event Plugin

Copy the matching JAR from `plugins/spring-event/target/` into the official Agent's `plugins/` directory, then restart the application. Remove the JAR and restart to disable. For async events also enable the official JDK threadpool plugin; no second context propagation implementation is included.

Targets Spring 5.x through the latest stable Spring Framework standard SimpleApplicationEventMulticaster; consult CI for verified versions. It creates dispatch and listener Local spans, records event type and listener identity, and does not serialize event objects. Listener identity is captured once from adapter constructor arguments via EnhancedInstance; no private-field reflection. Keep extensions-spring-event-metadata enabled when using either event tracing definition. Uses existing official spring-annotation (93) and spring-tx (78) component IDs for ordinary and transactional Local spans; the layer remains unspecified (not HTTP/RPC/MQ). Legacy (5.0–5.2) and modern (5.3+) transactional listener dispatch and actual process callbacks are distinguished. Other multicaster implementations, asynchronous transactional semantics and additional Spring versions require validation. No OAP changes are intended.

## Configuration

Append missing plugin configuration to the official Agent's configuration using [config/agent.config](config/agent.config):

```bash
bash scripts/append-config.sh /opt/skywalking-agent/config/agent.config
```

Each plugin's existing active property (including false) skips its entire configuration block; otherwise only missing keys are appended. Existing values are never replaced. To adopt new settings for an already configured plugin, add the desired keys manually from the template (or pass -Dskywalking.plugin.springevent.trace_transactional_dispatch=true / -Dskywalking.plugin.springevent.trace_only_active=true). The template contains only extension settings with official-style environment placeholders. Install the matching plugin JARs in plugins/ and enable the official async propagation plugin as needed. Both extensions are on by default; no application config is needed. Restart to apply.

| Environment variable | Default | Purpose |
| --- | --- | --- |
| SW_PLUGIN_SPRINGEVENT_ACTIVE | true | Event plugin switch |
| SW_PLUGIN_SPRINGEVENT_TRACE_PUBLISH | true | Publish spans |
| SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER | true | Ordinary listener spans |
| SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL | true | Transactional event master switch (actual process and optional dispatch) |
| SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH | false | Optional transaction synchronization registration-attempt span |
| SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE | false | Require an existing Agent context; preserve standalone events by default |
| SW_PLUGIN_SPRINGEVENT_INCLUDE_PACKAGES | empty | Event type prefixes to include |
| SW_PLUGIN_SPRINGEVENT_EXCLUDE_PACKAGES | org.springframework. | Event type prefixes to exclude |
| SW_PLUGIN_SPRINGEVENT_LISTENER_INCLUDE_PACKAGES | empty | Resolved listener class prefixes to include |
| SW_PLUGIN_SPRINGEVENT_LISTENER_EXCLUDE_PACKAGES | org.springframework. | Resolved listener class prefixes to exclude |
| SW_PLUGIN_SPRINGTHREADPOOL_ACTIVE | true | Read-only pool monitoring switch |
| SW_PLUGIN_SPRINGTHREADPOOL_MAX_POOLS | 32 | Lifetime name limit per plugin classloader, clamped to 0–128 |
| SW_PLUGIN_SPRINGTHREADPOOL_INCLUDE_NAMES | empty | Original thread-name prefixes to include |
| SW_PLUGIN_SPRINGTHREADPOOL_EXCLUDE_NAMES | empty | Original thread-name prefixes to exclude |

Prefix lists are comma-separated; exclusions win. Listener filters apply to the resolved listener identity, independently of event type filters, including transactional callbacks. They suppress only extension spans, not listener execution or official executor wrapper spans. Unresolved framework adapters may be excluded by default; clear the listener exclusion to inspect them. Empty includes mean all; empty excludes mean none. Filters do not alter business execution. The global official Meter settings still apply; nine gauges per pool count toward the Agent's total meter limit. The template does not override sampling, OAP addresses or official Meter settings. JVM -Dskywalking.<config-key>=<value> works without appending the template; env aliases require the template. JVM properties override file values; Agent options take precedence.

The plugin does not implement separate async propagation or measure the actual @Async business-method execution time at the event span.

## Manual test demo

See [demo/README.md](demo/README.md). Set the OAP gRPC address in `demo/agent.yml`, then build and start separately:

```bash
bash scripts/build.sh -DskipTests
bash scripts/start.sh
```

`start.sh` reuses the built Demo, matching plugin JARs and Agent distribution without running Maven. Export the same `SW_AGENT_VERSION` and `SW_AGENT_HOME` for both commands when overriding the defaults. The Demo reports application logs to OAP by default using the official Logback toolkit; set `log-report: false` in `demo/agent.yml` to keep console-only logging. CI exercises Demo endpoints and appender startup without OAP. No extra UI or Node runtime is needed.

## Enhancement generator

Optional offline YAML compiler for official Spring Annotation and Customize Enhance plugins. See [generator usage and safety policy](docs/enhance-generator.md). Run `bash scripts/generate-enhance.sh` (or `--dry-run`) to use the default Demo paths and a temporary Demo Agent. For explicit application inputs, pass `--agent-home` pointing to the actual target Agent; its effective config and installed plugin definitions determine Event coverage. Disabled in the Demo by default; enable with `DEMO_ENHANCE=true bash scripts/start.sh` after building all four JARs.

## Framework versions

Daily CI runs two production-target Boot jobs. A manual workflow_dispatch run expands to nine jobs covering each Spring Framework minor branch from 5.0 through 7.1: Boot integration covers 5.2, 5.3 and 6.2; six framework-only jobs cover the remaining branches. Run the full matrix on the exact candidate revision before release or merging changes to instrumentation, compatibility logic, Agent/framework versions or JVM support; routine changes need only daily regression. The workflow does not infer major changes automatically. The verified official Agent distribution is cached by version. All jobs run actual-Agent checks, all Boot jobs exercise the Demo HTTP endpoints, and both production targets run config override regressions. Only the Boot 2.3/JDK 8 job uploads the canonical plugin JARs and config; each Boot job uploads its own Demo. To verify another patch/JDK combination, use the existing local build and smoke commands. To test a new framework release without changing the Demo BOM:

```bash
export SPRING_VERSION=7.1.0
bash scripts/build.sh -pl plugins/spring-event,plugins/threadpool-monitor -Dspring.version="$SPRING_VERSION"
bash scripts/smoke-test.sh
```

Use a supported JDK. Framework-only cases test standard imperative events and read-only meters, not full Boot 4 or reactive transaction compatibility. New release branches should be added after checking upstream signatures. See [AGENTS.md](AGENTS.md) for maintenance policy.

The root POM defines all supported Spring/Boot pairs. Default: Boot 2.3.12.RELEASE / Spring 5.2.15.RELEASE. Switch with `bash scripts/build.sh -Pboot-2.7` or `-Pboot-3.5`; use JDK 21 for the latter. The two plugins remain single Java 8-targeted JARs per Agent version, not per Boot version. Build the Demo with `bash scripts/build.sh -pl demo -Pboot-3.5`, then start using `bash scripts/start.sh` (both matching plugin JARs must already exist). See CI results before claiming compatibility.

## Compatibility targets

Java 8-compatible plugins, Boot 2.3/2.7/3.5 and representative Spring 5.x–7.1, Java Agent 9.6.0 initially; OAP 10.4.0 and 11.1.0 with Elasticsearch or BanyanDB. These are targets, not verified compatibility claims.

Independent modules, minimal dependencies, no application source changes, no Agent/OAP core changes without explicit justification. This project is not an official Apache SkyWalking distribution.

License: [Apache-2.0](LICENSE).
