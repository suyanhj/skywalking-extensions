# Repository instructions

- Active scope: Spring Event and read-only Spring ThreadPoolTaskExecutor metrics. Span Grouping is deferred; no middleware listener work. Offline enhancement generation reuses official Spring Annotation/Customize Enhance plugins; no custom runtime business tracer.
- Reuse official Agent APIs and plugins. No Agent fork, OAP/UI source changes, business changes, JDK instrumentation, task wrapping or duplicate context propagation.
- Keep one Java 8-compatible JAR per plugin per Agent version. Split only for incompatible enhancement semantics; match classes/methods and use witnesses when needed.
- Ship append-only Agent configuration with native environment placeholders, sensible defaults and matching CI/Demo behavior; never override official settings or commit private deployment identifiers.
- Daily CI tests only Boot 2.3/JDK 8 and Boot 3.5/JDK 21 (actual Agent, Demo HTTP, config). Manual CI tests the complete Spring minor-version matrix. Run it on the candidate revision before release or merging changes to instrumentation, compatibility logic, Agent/framework versions or JVM support. Keep one canonical plugin artifact per Agent version.
- Centralize versions. Verify the current production Boot 2.3/JDK 8, upgrade Boot 3.5/JDK 21, and representative Spring 5.x through latest stable branches. New Agent versions require actual-Agent CI, not only compilation.
- Preserve business behavior, MDC, exceptions, sampling, span limits and trace references. Bound metrics; no sensitive payload collection. Do not claim unsupported coverage or zero overhead.
- Maintain the shared Demo for manual OAP acceptance and automated regression tests. Every user-visible tracing/metric scenario should have a reproducible manual endpoint, expected result and Trace ID or metric comparison; internal instrumentation assertions remain automated. Keep tests meaningful, docs concise, examples synthetic. Review PRs before merging.
- Read [design](docs/design.md) and [upgrade guide](docs/agent-upgrade.md). Update these rules when scope or compatibility policy changes.
