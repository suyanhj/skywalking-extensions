# Development rules

- Read [docs/design.md](docs/design.md) first. Only three modules are in scope; implement nothing until explicitly requested.
- Keep modules independent, Java 8 compatible initially, and changes small. Prefer upstream APIs; avoid Agent/OAP core modifications and duplicate instrumentation.
- Preserve trace IDs, references, sampling and span limits. UI grouping is lossless for recorded data, not a way to recover dropped spans.
- Instrumentation must fail safely, avoid sensitive payloads and unbounded retention/cardinality, and never alter application behavior.
- Add build files, CI and shared modules only as needed. Test real behavior and compatibility, not coverage for its own sake.
- Keep documentation concise. Use synthetic examples, never private business data. Work on feature branches and review changes before merging.
