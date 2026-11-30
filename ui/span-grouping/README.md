# Span Grouping

Independent read-only V1 viewer served by the demo at /trace-viewer/index.html. Set query-url in demo/agent.yml to the OAP HTTP GraphQL endpoint (typically port 12800). Paste a Trace ID. No Node runtime is required for the viewer; Node 20+ is only needed for local JS tests: node --test ui/span-grouping/grouping.test.mjs.

The viewer uses queryTrace and retains all recorded span objects, parent/child relations, tags, logs and references. Groups only consecutive siblings under a resolved parent with matching service, instance, component, operation, span type and peer; errors and unresolved parents stay separate. Expand each group and each member, search/highlight and toggle grouping. Completeness is unknown; counts cannot recover Agent span-limit or sampling losses.

Horizon native integration is not part of this initial implementation. OAP GraphQL schema and access need manual verification against your deployment. Do not expose this demo outside localhost; it can query stored trace data.
