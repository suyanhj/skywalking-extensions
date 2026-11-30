# Agent upgrade

1. Build the candidate: SW_AGENT_VERSION=x.y.z bash scripts/build.sh, or run Agent plugin compatibility with the candidate input.
2. Review upstream release notes and compiler/test failures. The exact Agent distribution is the compile dependency, including its relocated Byte Buddy classes; no Agent Fork, no copied Core, no separate Byte Buddy version.
3. Verify plugin loading and real traces with the candidate Agent. Exercise synchronous/async/nested Spring events, listener exceptions, no listeners, and existing threadpool propagation. Check Trace/Segment references, dropped spans, context cleanup, and application behavior.
4. Update the single skywalking.version property in the root POM, rerun CI, and deploy the matching version-labelled artifact. Rollback by removing the extension or restoring the previous matching Agent/plugin pair.

CI covers build, focused unit tests and an in-process real-Agent smoke test, not an OAP-backed compatibility guarantee. A new Agent may change its internal plugin API; compilation alone is not sufficient. Never silently reuse an older build against a new Agent.

Spring compatibility is a separate axis: use root Maven profiles boot-2.3, boot-2.7, boot-3.5 and run the corresponding JDK matrix. The manual CI agent_version input builds against the candidate Agent across the same nine-job matrix. Cache entries and canonical artifacts are isolated by Agent version. The Boot 2.3/JDK 8 job supplies the canonical plugin/config artifact, while other jobs validate their own builds; this is not a cross-deployment test of identical JAR bytes. Change the default Agent version only after all applicable tests pass.

For new Spring minor branches, add a representative stable patch to the framework-compatibility CI matrix. SPRING_VERSION selects the exact test dependency for build/smoke commands (pass -Dspring.version to build). Keep Boot integration profiles for real production environments; do not duplicate Demo modules or plugin JARs for each Spring minor. See AGENTS.md.
