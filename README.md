# SkyWalking Extensions

Independent extensions for Apache SkyWalking, focused on asynchronous business tracing, executor observability and large trace readability.

**Status: planning only. No implementation yet.**

| Module | Purpose |
| --- | --- |
| Spring Event Plugin | Trace Spring application events and listeners, including asynchronous and nested events. |
| ThreadPool Monitor Plugin | Monitor executor state, queue delay, execution time and rejection. |
| Span Grouping | Collapse repeated sibling spans without changing the original trace. |

See [design and acceptance criteria](docs/design.md).

## Compatibility targets

Java 8+, Spring Framework 5 / Spring Boot 2, Java Agent 9.6.0 initially; OAP 10.4.0 and 11.1.0 with Elasticsearch or BanyanDB. Newer versions and Horizon integration require validation. These are targets, not verified compatibility claims.

## Planned layout

```text
plugins/spring-event/       # Maven module
plugins/threadpool-monitor/ # Maven module
ui/span-grouping/           # UI / trace analysis
config/                     # Optional agent, MAL and UI config
examples/                   # Minimal reproducible applications
docs/                       # Design and usage
```

Create build files, directories and CI only when needed. No empty scaffolding.

## Principles

Independent modules, minimal dependencies, no application source changes, no Agent/OAP core changes without explicit justification. Preserve trace semantics and protect application stability. This project is not an official Apache SkyWalking distribution.

Intended license: Apache-2.0; add the license before implementation.
