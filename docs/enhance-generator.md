# 增强配置生成器

纯 Go 实现的离线规则编译工具，复用官方 Spring Annotation 和 Customize Enhance 两个可选插件，不增加自研运行时增强。初始配置语法以 Agent 9.6.0 为基准，升级需真实 Agent CI 验证。

## 职责边界

部署环境固定。默认增强生成命令只负责上述两个官方插件的配置转换、匹配及生成，官方原生配置可以直接使用，无需本工具。不负责全局插件冲突检查、配置漂移检测、运行时管理，也不扩展官方插件的运行时能力。

另提供独立的 [Agent 插件选择器](plugin-selector.md)（plugins 子命令），支持业务 JAR、POM、Maven 依赖树、Gradle runtimeClasspath 和源码 import；不改变原有增强配置命令。

## 构建与使用

从 GitHub Actions 工作流的 enhance-generator 构建产物下载对应平台二进制，按需校验 SHA256SUMS。Linux/macOS 解压后需赋予执行权限（chmod +x）。Windows 直接使用 .exe；不需要 Go、JDK、Maven 或 Bash。

```bash
chmod +x enhance-generator-linux-amd64
./enhance-generator-linux-amd64 --jar /app/business.jar --config /app/enhance.yml --output /app/generated
```

可用产物：Linux amd64/arm64、Windows amd64、macOS amd64/arm64。Actions 产物有保留期限，正式版本通过标签自动发布到 GitHub Release，详见[发布指南](release.md)；不将二进制提交到源码目录。

从源码构建仅需要 Go 1.23+（CI 使用 Go 1.25），执行 `bash scripts/build-generator.sh` 或在 tools/enhance-generator 中运行 `go test ./...` 和 `go build -o target/enhance-generator .`。独立二进制要求显式指定输入、规则和输出（Dry Run 无需输出）。项目现有的 config/enhance.yml 是 Demo 可运行示例，可复制后按实际业务修改；其中包含合成数据的参数/返回值 Tag 示例，生产使用前应关闭 capture_values 或逐项审核，并先通过 --dry-run 检查匹配结果。以下 Bash 包装脚本提供原有 Demo 默认路径（需要 Demo 源码及 JAR；生成器独立发布不包含 Demo）；默认生成需已构建 Demo JAR，但无需 Agent 或扩展插件。

```bash
bash scripts/generate-enhance.sh             # 默认 Demo 规则和输出
bash scripts/generate-enhance.sh --dry-run   # 仅预览
bash scripts/generate-enhance.sh --jar /app/business.jar --config /app/enhance.yml --dry-run
bash scripts/generate-enhance.sh --jar /app/business.jar --config /app/enhance.yml --output /app/generated
```

| 参数 | 用途 |
| --- | --- |
| --jar | 扫描 JAR/WAR，可重复指定；默认 demo/target/extension-demo.jar |
| --classes | 扫描 class 目录，可重复指定；指定任一业务输入后不再默认扫描 Demo |
| --config | YAML 规则，默认 config/enhance.yml |
| --output | 输出目录，默认 demo/target/enhance |
| --dry-run | 在控制台列出两种插件最终匹配的类及具体方法签名，不写生成结果 |
| --help | 查看帮助，无需提前构建 |

表中默认路径仅适用于 scripts/generate-enhance.sh；直接执行二进制没有默认业务输入、配置或输出路径。包装脚本默认路径基于项目根目录；显式相对路径基于调用目录。包装脚本优先使用 tools/enhance-generator/target 下的本机二进制，也可使用 PATH 中的 enhance-generator。不需要目标 Agent 路径，也不读取其配置。

输出三个文件：

| 文件 | 用途 |
| --- | --- |
| customize_enhance.xml | 官方 Customize Enhance 方法规则 |
| agent.properties | 官方增强插件配置（Java Properties 转义格式） |
| plugins.list | 需要启用的官方可选插件 |

先审核生成结果，再启用列表中的官方 JAR。将属性合并到部署配置（避免重复键），或使用等价的 JVM 属性。不要部署空 Spring Annotation 正则，它会匹配全部受支持的注解类。Demo 每次启动重新复制 Agent，拒绝已有增强插件造成的冲突，将生成的 agent.properties 合并到副本 config/agent.config（只替换同名生成属性，缺失则追加，保留 Java Properties 转义），直接使用官方配置文件启动，不再传递生成的 JVM -D 参数。原始 SW_AGENT_HOME 不变。生成器本身不修改 Agent。应用字节码或 YAML 规则变化后重新生成，使用官方配置启动应用。

## 匹配规则

```yaml
enabled: true
mode: customize-enhance
rules:
  - packages: com.example.service
    classes: "*Service"
    exclude:
      methods: ["get*", "set*"]
  - classes: com.example.util.OrderHelper
    methods: [query, "calculate(int)", "find(Long)", "format(string)", "batch(List<String>)", "merge(Map<String, List<Long>>, String...)"]
```

| 全局配置 | 默认值 | 说明 |
| --- | --- | --- |
| enabled | false | 是否生成规则 |
| mode | customize-enhance | 默认精确生成 XML；可显式选择 auto 或 spring-annotation |
| include_dependencies | false | 扫描 Fat JAR/WAR 内部依赖 JAR |
| max_classes | 200 | 匹配类数量上限 |
| max_methods | 1000 | 匹配方法数量上限 |
| capture_values | false | 允许显式采集参数或返回值 |
| rules | 空 | 匹配规则列表 |

packages/classes/methods 支持单值或列表。包按边界前缀匹配；类和方法名支持 *、?。必须提供具体包或限定类名；不同维度为 AND，同维度列表为 OR。exclude 仅作用于当前规则，多条规则匹配结果取并集。整条规则最终匹配不到方法时报错并停止生成。若 methods 列表只有部分表达式未匹配到任何符合条件的方法，则在控制台输出 [WARN]（包含规则序号、表达式及类/包范围），其余匹配正常生成；不要求列表中的每个方法在每个类中都存在。方法级 exclude 有意排除的已匹配方法不产生此警告，exclude 未命中也不告警。methods 与 exclude.methods 的签名格式在匹配前检查，括号不完整、空参数项等错误直接报错，不会被其他有效匹配掩盖。

方法参数可省略，表示匹配所有重载；() 表示无参。int 与 Integer 不同，long 与 Long 不同。string 是 java.lang.String 的别名；简单类名与真实字节码类型匹配，同名类型请用全限定名。数组支持 String[]、int[] 等 Java 写法，也支持可变参数 String...、int...（仅最后一个参数），均按 JVM 数组类型匹配，不区分普通数组与 varargs 声明。泛型支持 List<String>、Map<String, List<Long>>、List<? extends Number>[] 等简写，按泛型擦除后的实际参数类型匹配，不验证泛型实参，不做泛型继承分析。含括号、逗号或泛型的表达式建议使用 YAML 引号。包含和排除方法规则使用相同解析逻辑。生成 XML 使用实际二进制签名，如 int.class、java.lang.Long、[Ljava.lang.String;。

仅扫描直接声明的具体方法。排除构造方法、synthetic/bridge/native/abstract 方法、常见 Object 方法、已知 MVC/@Async/@Scheduled/@Trace 方法及 Controller/Configuration 类。事件监听方法不再根据其他插件状态自动排除，由 YAML 明确选择。其他现有静态排除规则并非全局插件冲突检查。

默认使用 Customize Enhance，即使是完整 Spring Service 类也生成方法级 XML；规则内可显式覆盖全局 mode。原有显式 mode: auto 或 mode: spring-annotation 配置行为不变。此前省略 mode 的配置升级后会改用 Customize Enhance，如需保持原自动选择行为请显式设置 mode: auto。

自动模式仅在直接标注受支持 Spring 注解的类中，Spring Annotation 的 public 实例方法覆盖范围与实际选中方法完全一致时使用该插件。指定方法、方法排除或高级选项使用 Customize Enhance。同一个类只选择一种增强方式，显式模式冲突或 Tag 值冲突时报错。也可强制指定 spring-annotation 或 customize-enhance。

支持普通 JAR、Spring Boot Fat JAR、WAR、class 目录及重复输入。内部 BOOT-INF/lib 或 WEB-INF/lib JAR 需开启 include_dependencies。不扫描多版本 JAR 的版本化条目及运行时生成类；重复二进制类名时报错。max_classes/max_methods 限制生成规则数量，不是运行时 Span 上限。

## 事件监听方法

生成器不读取 Event 插件配置，不扫描已安装插件。@EventListener、@TransactionalEventListener 和 onApplicationEvent 与普通方法一样按匹配规则处理（仍适用通用方法限制）。如需避免重复观测，通过 YAML 的 exclude 明确排除监听方法或监听器类。例如：

```yaml
enabled: true
rules:
  - packages: com.example.service
    exclude:
      methods: [onApplicationEvent, handleEvent, afterCommit]
```

排除范围由规则作者决定；生成器不管理 Event 插件及其他运行时增强。

## 数据采集与安全

默认仅追踪耗时和异常，不显式采集实参及返回值。Tag 是真实业务值，会存入 Trace，可能被查询；异常消息本身也可能包含敏感数据。

仅显式设置 capture_values: true 后，才允许对唯一匹配方法采集直接的 arg[n]、returnedObj。支持八种基本类型及对应包装类型、String；不允许任意对象、数组/集合、Getter/字段表达式、动态操作名及 Span Log。敏感键名会被拒绝，但不保证识别敏感值；数值及字符串都可能是个人信息，必须人工审核，例如只采集批大小或非敏感分类，不采集 ID、凭据、账户号码。无运行时脱敏或截断，由官方插件按原生语义采集。operation_name 支持唯一方法的固定名称。

```yaml
enabled: true
capture_values: true
rules:
  - classes: com.example.service.BatchService
    methods: "process(int)"
    tags:
      batch.size: "arg[0]"
```

当前没有独立的仅追踪已有上下文、每 Segment 预算、深度控制或热更新能力，受官方采样及 Span 上限约束。建议从小范围规则开始，对比 CPU、分配开销及丢弃 Span。

## Demo 验证

构建三个 Java JAR（scripts/build.sh），准备生成器二进制（scripts/build-generator.sh 或下载后放入 PATH），设置 demo/agent.yml 的 enhance: true 或运行：

```bash
DEMO_ENHANCE=true bash scripts/start.sh
curl http://127.0.0.1:18080/demo/business
```

Demo 默认只启用官方 Customize Enhance，不依赖 Spring Annotation；Spring Event 独立追踪事件，官方线程池插件负责异步上下文传播。示例覆盖 Spring Service、静态 Helper 和普通实例方法 DemoBusinessProbe.describe。Demo 规则仅对该合成实例方法显式启用参数/返回值 Tag。CI 复用现有冒烟流程，检查 Dry Run 不写文件、生成签名、真实 Agent 完成的 Segment（固定 Span 名、父子关系、无重复 Span、Long/String/boolean/返回值 Tag），并调用 HTTP 接口，断言 value=18、description=synthetic:3:2:true:2 及入口、Service、两种 calculate 重载的四个独立非负 Span ID。另外通过 DemoBusinessFlow 的 XML 规则观察同类方法嵌套、Apache HttpClient 4.5.14 真实本机 HTTP 请求和线程池异步结算；默认 count=3 时 order.total=270、available=97、settlement.reference=DEMO-270，CI 对比 HTTP 与异步分支的 Trace ID。完整 OAP 入库和界面展示仍须手动验证。
