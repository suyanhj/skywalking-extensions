# 增强配置生成器

Java 8 兼容的离线规则编译工具，复用官方 Spring Annotation 和 Customize Enhance 两个可选插件，不增加自研运行时增强。初始配置语法以 Agent 9.6.0 为基准，升级需真实 Agent CI 验证。

## 职责边界

部署环境固定。本工具只负责上述两个官方插件的配置转换、匹配及生成，官方原生配置可以直接使用，无需本工具。不负责全局插件冲突检查、配置漂移检测、运行时管理，也不扩展官方插件的运行时能力。

## 构建与使用

单独构建：`bash scripts/build.sh -pl tools/enhance-generator`。默认 Demo 调试还需要已构建 Demo、两扩展插件 JAR 及对应 Agent。

```bash
bash scripts/generate-enhance.sh             # 默认 Demo 规则和输出
bash scripts/generate-enhance.sh --dry-run   # 仅预览
bash scripts/generate-enhance.sh --jar /app/business.jar --agent-home /opt/skywalking-agent --config /app/enhance.yml --dry-run
bash scripts/generate-enhance.sh --jar /app/business.jar --agent-home /opt/skywalking-agent --config /app/enhance.yml --output /app/generated
```

| 参数 | 用途 |
| --- | --- |
| --jar | 扫描 JAR/WAR，可重复指定；默认 demo/target/extension-demo.jar |
| --classes | 扫描 class 目录，可重复指定；指定任一业务输入后不再默认扫描 Demo |
| --agent-home | 实际目标 Agent 根目录，显式业务输入时必填 |
| --agent-options | 与目标 JVM 的 -javaagent 参数等号后的配置字符串一致 |
| --config | YAML 规则，默认 config/enhance.yml |
| --output | 输出目录，默认 demo/target/enhance |
| --dry-run | 预览匹配与插件选择，不写生成结果 |
| --help | 查看帮助，无需提前构建 |

默认路径基于项目根目录；显式相对路径基于调用目录。未指定输入和 --agent-home 时，共用 start.sh 的准备逻辑创建临时 Demo Agent。生产环境必须指定实际已配置的 Agent，而不是配置模板。

输出三个文件：

| 文件 | 用途 |
| --- | --- |
| customize_enhance.xml | 官方 Customize Enhance 方法规则 |
| agent.properties | 官方增强插件配置（Java Properties 转义格式） |
| plugins.list | 需要启用的官方可选插件 |

先审核生成结果，再启用列表中的官方 JAR。将属性合并到部署配置（避免重复键），或使用等价的 JVM 属性。不要部署空 Spring Annotation 正则，它会匹配全部受支持的注解类。Demo 使用可丢弃的 Agent 副本，拒绝已有增强插件造成的冲突，通过 JVM -D 加载属性。生成器本身不修改 Agent。应用、规则或实际 Agent 配置变化后重新生成并重启，不同部署不得共用输出目录。

## 匹配规则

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

| 全局配置 | 默认值 | 说明 |
| --- | --- | --- |
| enabled | false | 是否生成规则 |
| mode | auto | 自动选择官方增强方式 |
| include_dependencies | false | 扫描 Fat JAR/WAR 内部依赖 JAR |
| max_classes | 200 | 匹配类数量上限 |
| max_methods | 1000 | 匹配方法数量上限 |
| capture_values | false | 允许显式采集参数或返回值 |
| rules | 空 | 匹配规则列表 |

packages/classes/methods 支持单值或列表。包按边界前缀匹配；类和方法名支持 *、?。必须提供具体包或限定类名；不同维度为 AND，同维度列表为 OR。exclude 仅作用于当前规则，多条规则匹配结果取并集。规则匹配不到方法时报错。

方法参数可省略，表示匹配所有重载；() 表示无参。int 与 Integer 不同，long 与 Long 不同。string 是 java.lang.String 的别名；简单类名与真实字节码类型匹配，同名类型请用全限定名。数组支持 String[]、int[] 等 Java 写法。生成 XML 使用实际二进制签名，如 int.class、java.lang.Long、[Ljava.lang.String;。

仅扫描直接声明的具体方法。排除构造方法、synthetic/bridge/native/abstract 方法、常见 Object 方法、已知 MVC/@Async/@Scheduled/@Trace 方法及 Controller/Configuration 类；事件方法按实际 Event 覆盖状态排除。注解判断不是所有第三方插件增强点的完整清单。

自动模式仅在直接标注受支持 Spring 注解的类中，Spring Annotation 的 public 实例方法覆盖范围与实际选中方法完全一致时使用该插件。指定方法、方法排除或高级选项使用 Customize Enhance。同一个类只选择一种增强方式，显式模式冲突或 Tag 值冲突时报错。也可强制指定 spring-annotation 或 customize-enhance。

支持普通 JAR、Spring Boot Fat JAR、WAR、class 目录及重复输入。内部 BOOT-INF/lib 或 WEB-INF/lib JAR 需开启 include_dependencies。不扫描多版本 JAR 的版本化条目及运行时生成类（目录输入仍需避免重复类）；重复二进制类名时报错。max_classes/max_methods 限制生成规则数量，不是运行时 Span 上限。

## 与 Event 插件协作

YAML 只描述业务规则，不重复定义 Event 开关。

生成器读取实际目标 Agent 的 config/agent.config（或相同的 -Dskywalking_config 路径），复用该 Agent 自身的配置占位符解析工具，再应用 skywalking.* JVM 属性及 --agent-options（与 -javaagent:...=OPTIONS 相同）。普通环境变量只有在 Agent 配置中引用时生效，与官方 Agent 一致。

同时检查 plugin.mount、已安装 JAR 的 skywalking-plugin.def 和 plugin.exclude_plugins，读取 Event 总开关及普通/事务监听器开关。缺失属性采用扩展内置默认值；未知 YAML 配置或不合法布尔值时报错，不静默猜测。

识别直接注解及已扫描到定义的组合注解。继承、未扫描的外部注解、运行时事件过滤和编程式监听器仍无法完整识别；任一监听模式启用时保守排除 onApplicationEvent。这属于静态覆盖判断，不能保证某次具体调用必定存在 Event Span。对应 Event 覆盖关闭时，匹配到的监听方法可作为普通业务方法追踪。不新增运行时拦截器。

## 数据采集与安全

默认仅追踪耗时和异常，不显式采集实参及返回值。Tag 是真实业务值，会存入 Trace，可能被查询；异常消息本身也可能包含敏感数据。

首版禁止字符串、对象、Getter/字段表达式、动态操作名及 Span Log。仅显式设置 capture_values: true 后，才允许对唯一匹配方法采集直接的基本类型布尔值或数值 arg[n]、returnedObj；敏感键名会被拒绝。数值仍可能是个人信息，必须人工审核，例如只采集批大小，不采集 ID、凭据、账户号码。无运行时脱敏或截断。operation_name 支持唯一方法的固定名称。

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

构建全部四个 JAR，设置 demo/agent.yml 的 enhance: true 或运行：

```bash
DEMO_ENHANCE=true bash scripts/start.sh
curl http://127.0.0.1:18080/demo/business
```

示例覆盖一个 Spring Service 和普通静态 Helper，接口返回合成业务结果及 Trace ID。CI 生成规则、加载两种官方可选插件、调用真实 Agent HTTP 接口，断言业务结果为 18，并检查入口、Service、两种 calculate 重载的四个独立非负 Span ID。现有 @Trace 和受 Event 覆盖的方法不重复选择。完整 OAP 链路树仍须手动验证。
