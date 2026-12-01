# Enhancement generator

A Java 8-compatible offline rule compiler for the two official optional plugins. No custom runtime instrumentation. Agent 9.6.0 syntax is the initial baseline; verify new releases with actual-Agent CI.

Build: `bash scripts/build.sh -pl tools/enhance-generator`. Generate or preview (build the Demo JAR too for default inputs):

```bash
bash scripts/generate-enhance.sh             # default Demo rules and output
bash scripts/generate-enhance.sh --dry-run   # preview default Demo rules
bash scripts/generate-enhance.sh --jar /app/business.jar --agent-home /opt/skywalking-agent --config config/enhance.yml --dry-run
bash scripts/generate-enhance.sh --jar /app/business.jar --agent-home /opt/skywalking-agent --config config/enhance.yml --output /app/generated
```

Omitted options default independently to demo/target/extension-demo.jar (unless any --jar or --classes is supplied), config/enhance.yml and demo/target/enhance, relative to the repository root. Explicit paths are relative to the caller's working directory. Without explicit application inputs or --agent-home, prepare a temporary Demo Agent using the same helper as start.sh (requires built extension JARs and a matching Agent distribution). Explicit --jar/--classes require --agent-home; production must select the actual configured Agent, not a template. --dry-run never writes files. For production provide your own inputs, configuration and output directory. --help works before building.

Output: customize_enhance.xml, agent.properties (Java Properties escaping), and plugins.list. Review files and enable only the listed official optional JARs. Merge properties with deployment configuration without duplicate keys, or use equivalent JVM properties. Do not deploy an empty Spring Annotation regex: it matches all supported annotated classes. Demo uses a disposable Agent copy, refuses existing installed enhancement plugins, and passes generated properties using JVM -D. The CLI does not modify the Agent. Regenerate after application/rule changes and restart. Do not share output paths across deployments.

## Rules

```yaml
enabled: true
mode: auto
rules:
  - packages: com.example.service
    classes: "*Service"
    exclude:
      methods: ["get*", "set*"]
  - classes: com.example.util.OrderHelper
    methods: [query, "calculate(int)", "find(Long)", "format(string)"]
```

Use a single string or list for packages/classes/methods. Package matches are boundary-aware prefixes; class/method names support * and ?. A concrete package or qualified class pattern is required. Dimensions are AND; values within each dimension are OR. Exclusions are rule-local; matching rules union selected methods. No argument list means all overloads; () means zero args. Primitive int and boxed Integer are distinct; long and Long are distinct. string aliases java.lang.String; short class names compare to actual bytecode type names. Use qualified names to disambiguate same simple names. Arrays accept Java syntax (String[], int[]). Generated XML uses the real binary signature (int.class, java.lang.Long, [Ljava.lang.String;). Unmatched rules fail generation. Only declared concrete methods are scanned; constructors, synthetic/bridge/native/abstract methods, common Object methods, known MVC/async/event/Trace methods and controller/configuration classes are excluded. Annotation heuristics are not a complete inventory of other plugins' enhancement points.

Auto uses Spring Annotation only when its public declared instance method matcher exactly covers the selected methods of a directly annotated class. Any method-level selection/exclusion or advanced option uses Customize Enhance. Overlapping rules produce one backend per class; conflicting explicit backends or tag values fail. Forced modes: spring-annotation or customize-enhance. Ordinary JAR, Boot fat JAR, WAR and classes directory inputs supported; repeat --jar/--classes. Nested BOOT-INF/lib or WEB-INF/lib JARs require include_dependencies: true. Multi-release versioned entries and runtime-generated classes are not scanned; duplicate binary names fail. Set max_classes/max_methods to limit generated rules (not runtime span count).

## Event overlap

The YAML only selects business methods. There are no duplicate Event switches.
Generation reads the actual target Agent's config/agent.config (or the same -Dskywalking_config path), resolves placeholders using that Agent distribution's own helper, then applies skywalking.* JVM system properties and any supplied --agent-options (the identical string used with -javaagent:...=OPTIONS). Normal environment placeholders work only when referenced in agent.config, just as in the Agent. It also checks plugin.mount, installed skywalking-plugin.def entries, and plugin.exclude_plugins. The Event listener flags are read from the target configuration; missing flags use the extension's defaults. Unknown configuration/invalid booleans fail generation rather than guessing. Regenerate whenever the target Agent configuration, installed plugins or application changes.

Direct annotations and composed annotations whose definitions were scanned are recognized. Inherited/external annotations, runtime event filters and programmatic listeners are not fully resolved; onApplicationEvent is conservatively excluded while either listener mode is enabled. This is static coverage, not proof of a particular invocation's Event span. If Event coverage is disabled, selected listener methods can be traced as ordinary business methods. No new runtime interceptor is introduced.

## Data collection

Default is timing and errors only, with no explicit argument or return tags. Tags are real business values, stored in traces and potentially searchable. Exception messages can still contain sensitive data. First version rejects strings, objects, getter/field expressions, dynamic operation names and span logs. Explicit capture_values: true permits direct primitive boolean/numeric arg[n] or returnedObj on exactly one resolved method; known sensitive key names are blocked. Numeric values can still be personal data, so opt in only for reviewed non-sensitive fields (e.g. batch size), never IDs, credentials or account numbers. No runtime masking or truncation is provided by this offline generator. An optional static operation_name is allowed for exactly one resolved method.

```yaml
enabled: true
capture_values: true
rules:
  - classes: com.example.service.BatchService
    methods: "process(int)"
    tags:
      batch.size: "arg[0]"
```

No separate active-context-only gate, per-segment budget, depth control or hot reload is implemented. Official sampling and span limits apply. Start with small rules and compare CPU, allocation and dropped spans.

## Demo

Build all four JARs; set enhance: true in demo/agent.yml or use DEMO_ENHANCE=true bash scripts/start.sh. The sample rules cover a Spring service and a plain static helper. GET /demo/business returns a synthetic result and traceId. Compare the nested business spans and the two overloaded calculate calls in OAP. Existing @Trace/event methods are not selected. CI generates rules, loads official optional plugins and exercises the HTTP endpoint without OAP; manual trace-tree verification remains necessary.
