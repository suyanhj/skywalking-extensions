# SkyWalking Extensions

Apache SkyWalking 独立扩展项目，补充 Spring 异步业务追踪、自定义线程池指标及大型链路可读性。

| 模块 | 定位与状态 |
| --- | --- |
| Spring Event Plugin | 命令式 Spring 事件追踪，兼容性以真实 Agent CI 为准 |
| ThreadPool Monitor Plugin | 基于原生 thread_pool 的只读 Spring 线程池监控 |
| Enhance Generator | 离线 YAML 规则生成器，复用官方 Customize Enhance（默认）与 Spring Annotation（兼容） |
| Horizon 请求分析扩展 | 独立 UI 扩展，包含 Span 分组与折叠 |

详见[设计与验收标准](docs/design.md)。Horizon 请求分析扩展的当前功能及构建部署见 [Horizon 扩展说明](ui/horizon/README.md)，早期规划见 [需求评审](docs/horizon-http-traces.md)。

两个插件单独及同时启用时的吞吐、分配量和延迟见 [Spring 事件追踪和线程池监控压测](docs/benchmarks/2026-12/README.md)。新旧版本可通过 PR 的 benchmark 标签按需运行 [离线 CI 性能回归](docs/benchmarks/README.md)，普通 CI 不运行压测。

## 构建

环境：JDK 8+、稳定版 Maven 3.9.0 或以上、Bash、curl、tar、sha512sum。脚本在下载 Agent 或依赖之前检查 Maven，版本不满足时请手动安装或升级。

```bash
bash scripts/build.sh                                # 两个 Java 插件和 Demo，共五个 JAR
bash scripts/build.sh -pl plugins/spring-event,plugins/spring-event-5.0-5.2,plugins/spring-event-5.3-plus # 仅事件插件
bash scripts/build.sh -pl plugins/threadpool-monitor # 仅线程池插件
bash scripts/build.sh -pl demo                       # 仅 Demo
bash scripts/build-generator.sh                      # 独立 Go 生成器，无需 Java/Maven/Agent
bash scripts/build.sh -pl plugins/spring-event,plugins/spring-event-5.0-5.2,plugins/spring-event-5.3-plus,plugins/threadpool-monitor # 两个插件
# 不修改默认版本，测试候选 Agent
SW_AGENT_VERSION=9.7.0 bash scripts/build.sh
```

默认 Agent 版本由根目录 `pom.xml` 管理。首次构建优先从同版本官方 Docker 镜像提取完整 Agent（已有镜像直接复用，否则拉取轻量 Alpine 镜像，不启动容器）；Docker 不可用时回退 Apache 发行包并校验压缩包 SHA-512。记录来源和 JAR SHA-512，后续校验并复用 `.agent/<version>/skywalking-agent`，无需联网获取 Agent；缓存缺失或损坏时重新获取。镜像由 Docker 校验内容摘要，不等同于 ASF 发行包 SHA-512 验证。Maven 依赖仍可能需要联网，`mvn clean` 不清理 Agent 缓存。快速打包可用 `bash scripts/build.sh -DskipTests`，不能替代 CI。插件直接使用 Agent 已重定位的 Byte Buddy API，不打包 Agent 本身，也不依赖官方向 Maven Central 发布 Agent Core。

默认 `SW_AGENT_SOURCE=auto`，可设 `docker`（仅镜像）或 `archive`（仅正式发行包）；`SW_AGENT_IMAGE` 可指定调用方确认版本一致的镜像（例如镜像仓库代理）。已缓存发行包和镜像均可被 auto 复用；显式来源仅复用该来源缓存。

离线构建可指定解压后的 `SW_AGENT_HOME` 和实际 `SW_AGENT_VERSION`，发行包及版本由使用者校验，Maven 依赖仍需可用。构建与部署的 Agent 版本必须一致，不假设二进制兼容。

涉及 Agent/生成器构建输入的常规 PR/main CI 独立构建 Go 生成器一次，运行 Boot 2.3/JDK 8 与 Boot 3.5/JDK 21，执行真实 Agent 基础冒烟、Demo HTTP 主流程和生成器实际加载（无需 OAP）。手动运行 Agent plugin compatibility 可执行完整九项 Java 兼容性矩阵并指定候选 Agent 版本；PR 添加 `full-matrix` 标签也会触发全矩阵，后续提交保持全量验证。详见[升级指南](docs/agent-upgrade.md)。

## Spring Event 插件

将三个匹配 Agent 版本的事件 JAR（spring-event-plugin 公共增强、spring-event-5.0-5.2-plugin、spring-event-5.3-plus-plugin）一同放入官方 Agent 的 `plugins/` 目录并重启；旧版单 JAR 升级时先清除旧产物。事务适配器按类名及 Witness 匹配，普通事件仅公共 JAR 增强一次。移除全部事件 JAR 后重启可禁用。异步事件需要启用官方 JDK threadpool 插件，本项目不重复实现上下文传播。

目标为 Spring 5.x 至最新稳定版本的标准 SimpleApplicationEventMulticaster（已验证版本见 CI）。创建发布分发及监听器 Local Span，记录事件类型、监听器身份，不序列化事件对象。监听器身份从适配器构造参数提取一次，通过 EnhancedInstance 保存，不反射访问私有字段。使用任一事件追踪定义时，请保持 `extensions-spring-event-metadata` 启用。

普通事件与事务事件分别复用官方 spring-annotation（93）和 spring-tx（78）组件 ID，Layer 未指定（不是 HTTP/RPC/MQ）。区分 Spring 5.0～5.2 和 5.3+ 的事务监听器分发与实际 process 回调；注册阶段 Span 默认关闭。其他 multicaster 实现、异步事务语义及新增 Spring 版本须另行验证，不修改 OAP。

## 配置

将 [config/agent.config](config/agent.config) 中缺失的插件配置追加到官方 Agent 配置：

```bash
bash scripts/append-config.sh /opt/skywalking-agent/config/agent.config
```

若某插件已存在 active 属性（包括 false），则跳过整个插件配置块；否则只追加缺失键，不替换原值。已配置的插件升级后，如需新配置项，请手动补充模板中的键，或使用 `-Dskywalking.plugin.springevent.trace_transactional_dispatch=true`、`-Dskywalking.plugin.springevent.trace_only_active=true` 等 JVM 参数。模板仅包含扩展项，采用官方风格环境变量占位符。安装匹配 JAR，按需启用官方异步插件，两个扩展默认开启，无需修改应用配置，重启生效。

| 环境变量 | 默认值 | 用途 |
| --- | --- | --- |
| SW_PLUGIN_SPRINGEVENT_ACTIVE | true | 事件插件总开关，false 时不安装事件方法和构造器拦截 |
| SW_PLUGIN_SPRINGEVENT_TRACE_PUBLISH | true | 发布分发 Span；false 不增强 multicastEvent |
| SW_PLUGIN_SPRINGEVENT_TRACE_LISTENER | true | 普通监听器 Span；与事务注册追踪均关闭时不增强 doInvokeListener |
| SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL | true | 事务事件总开关 |
| SW_PLUGIN_SPRINGEVENT_TRACE_TRANSACTIONAL_DISPATCH | false | 事务同步注册尝试 Span |
| SW_PLUGIN_SPRINGEVENT_TRACE_ONLY_ACTIVE | false | 仅追踪已有 Agent 上下文，默认保留独立事件 |
| SW_PLUGIN_SPRINGEVENT_LOG_EXCEPTION_DETAILS | false | 开启后将业务异常消息与堆栈写入事件 Span。默认仅记录异常类型，错误状态遵循 Agent 忽略规则 |
| SW_PLUGIN_SPRINGEVENT_INCLUDE_PACKAGES | 空 | 包含事件类型前缀 |
| SW_PLUGIN_SPRINGEVENT_EXCLUDE_PACKAGES | org.springframework. | 排除事件类型前缀 |
| SW_PLUGIN_SPRINGEVENT_LISTENER_INCLUDE_PACKAGES | 空 | 包含解析后的监听器类前缀 |
| SW_PLUGIN_SPRINGEVENT_LISTENER_EXCLUDE_PACKAGES | org.springframework. | 排除解析后的监听器类前缀 |
| SW_PLUGIN_SPRINGTHREADPOOL_ACTIVE | true | 只读线程池监控开关 |
| SW_PLUGIN_SPRINGTHREADPOOL_COLLECT_WORKER_COUNTS | true | 采集 active_size、task_count、completed_task_count。大线程池可关闭这三项以减少持锁遍历 |
| SW_PLUGIN_SPRINGTHREADPOOL_MAX_POOLS | 32 | 每个插件类加载器生命周期名称上限，限制为 0～128 |
| SW_PLUGIN_SPRINGTHREADPOOL_INCLUDE_NAMES | 空 | 包含原始线程名称前缀 |
| SW_PLUGIN_SPRINGTHREADPOOL_EXCLUDE_NAMES | 空 | 排除原始线程名称前缀 |

前缀列表以逗号分隔，排除优先；空包含表示全部，空排除表示不排除。监听器过滤与事件类型过滤独立，适用于事务回调，仅抑制扩展 Span，不影响业务执行或官方线程池包装。未解析出业务身份的框架适配器可能被默认排除，清空监听器排除项可检查此类事件。官方 Meter 总限制仍生效，每个线程池默认注册九个 Gauge，关闭工作线程计数后注册六个。模板不覆盖采样、OAP 地址或官方 Meter 配置。无需追加模板也可用 `-Dskywalking.<config-key>=<value>`；环境变量别名需要模板占位符。优先级为 Agent options > JVM 属性 > 配置文件（含占位符）。

数组事件按元素类型的包名前缀过滤，名称保留数组维度。Spring 5.3+ 的事务监听器工厂使用稳定名称 `TransactionalApplicationListener#forPayload`，监听器前缀作用于此名称，事件类型保存在 `event.type`。

事件插件不独立传播异步上下文，也不保证事件 Span 包含 @Async 方法实际业务执行耗时。

性能优先部署可只启用发布追踪：保持 active / trace_publish=true，并设置 trace_listener=false、trace_transactional=false。这样不增强监听器分发、事务回调和适配器构造方法；若仍需少数业务方法耗时，可结合生成器和官方 Customize Enhance 精确匹配。所有开关重启生效，保留原有插件定义名称及默认值。事务回调只匹配事务专用适配器；普通注解监听器不安装事务 processEvent 拦截。不需要事务追踪时仍建议关闭该开关。已存在的忽略上下文提前跳过事件元数据和 Span 创建；新产生的 NoopSpan 保留配对停止。普通监听器 Span 表示分发调用（包括条件判断），不保证条件命中或业务方法体实际执行；Spring 未分发的监听器不会产生 Span。

## 手动测试 Demo

详见 [Demo 使用说明](demo/README.md)。在 `demo/agent.yml` 设置 OAP gRPC 地址后：

```bash
bash scripts/build.sh -DskipTests
bash scripts/start.sh
```

启动脚本复用已构建 Demo、匹配插件和 Agent，不执行 Maven。覆盖版本或 Agent 路径时，两个命令使用一致的 `SW_AGENT_VERSION`、`SW_AGENT_HOME`。Demo 默认通过官方 Logback Toolkit 向 OAP 上报应用日志，设置 `log-report: false` 保留控制台日志。CI 无需 OAP 即可验证接口与 Appender 启动，不需要额外 UI 或 Node 运行时。

## 增强配置生成器

离线 YAML 规则编译工具，不增加运行时增强插件。自动扫描真实字节码，默认生成 Customize Enhance XML，保留显式 auto 和 spring-annotation 模式，仅依据业务字节码与 YAML 规则生成配置，不依赖 Agent 安装或其他插件状态。

```bash
bash scripts/generate-enhance.sh           # 使用默认 Demo 路径
bash scripts/generate-enhance.sh --dry-run # 预览
DEMO_ENHANCE=true bash scripts/start.sh    # 自动生成并加载规则
```

生成器采用纯 Go 二进制，运行时无需 Go、JDK、Maven 或 Agent。GitHub Actions 的 enhance-generator 产物包含 Linux amd64/arm64、Windows amd64、macOS amd64/arm64 及 SHA256SUMS，下载对应二进制即可直接使用；不向源码仓库提交二进制。Demo 默认关闭增强生成，开启前需准备五个 Java JAR 及对应平台的生成器。完整参数、匹配规则、数据安全及限制见[生成器指南](docs/enhance-generator.md)。

## 框架版本及测试策略

Agent 相关常规 CI 跑一个独立 Go 生成器构建任务及两个生产目标 Boot 任务，Boot 任务复用同一 Linux 二进制。手动 workflow_dispatch、带 `full-matrix` 标签的 PR 和正式 v* 标签执行九项 Java 兼容性任务及一个 Go 构建任务，覆盖 Spring 5.0 至 7.1 各小版本分支：Boot 集成覆盖 5.2、5.3、6.2，另外六项仅测试 Framework。发布或合并增强点、兼容逻辑、Agent/框架版本和 JVM 支持变更前，必须对准确候选提交运行完整矩阵；日常修改只需常规回归，工作流不自动判定重大变更。各任务使用按版本缓存且已校验的发行包，执行真实 Agent 检查；Boot 任务默认验证基础 Demo HTTP（同步/异步事件、事务提交/回滚、线程池、生成增强及业务链路）；完整矩阵的 Boot 任务使用 `--full` 执行全部 Demo 场景，并在两个生产目标执行独立 JVM 配置回归。仅 Boot 2.3/JDK 8 任务上传标准插件 JAR，每个 Boot 任务上传自己的 Demo。

不修改 Demo BOM 即可测试新 Framework 版本：

```bash
export SPRING_VERSION=7.1.0
bash scripts/build.sh -pl plugins/spring-event,plugins/spring-event-5.0-5.2,plugins/spring-event-5.3-plus,plugins/threadpool-monitor -Dspring.version="$SPRING_VERSION"
bash scripts/smoke-test.sh        # 基础冒烟（Framework-only 时不启动 Demo）
```

使用对应支持的 JDK。Framework 单独测试仅覆盖标准命令式事件及只读指标，不代表完整 Boot 4 或 Reactive 事务兼容；新增分支先检查上游签名。详见 [AGENTS.md](AGENTS.md)。

根 POM 管理全部 Spring/Boot 版本组合。默认 Boot 2.3.12.RELEASE / Spring 5.2.15.RELEASE，可用 `-Pboot-2.7` 或 `-Pboot-3.5` 切换（3.5 使用 JDK 21）。JAR 文件名仅使用插件名与 Agent 版本（例如 `spring-event-plugin-9.6.0.jar`），与官方插件命名风格一致；扩展项目版本由 Release Tag 与镜像标签标识，内部 Maven 开发坐标仍为 SNAPSHOT。升级时先移除旧版扩展 JAR（包括旧双版本命名），再复制新版四个 JAR，避免重复加载。每个 Agent 版本构建一套 Java 8 兼容产物：三个事件 JAR（公共、5.0–5.2、5.3+）及一个线程池 JAR，不按 Boot 版本重复打包。可用 `bash scripts/build.sh -pl demo -Pboot-3.5` 重建 Demo 后启动（匹配的插件 JAR 须已存在）。兼容性以实际 CI 为准。

本地已构建插件、Demo 和生成器后，可用 `bash scripts/smoke-test.sh` 执行基础冒烟，`bash scripts/smoke-test.sh --full` 执行完整配置与 Demo 回归；无需 OAP。压测继续通过 benchmark 标签或手动 CI 独立运行。

## 兼容性目标

Java 8 兼容插件、Boot 2.3/2.7/3.5、代表性 Spring 5.x～7.1、初始 Agent 9.6.0、OAP 10.4.0/11.1.0 与 Elasticsearch 或 BanyanDB。以上为目标，不代表全部已通过验证。

独立模块、最少依赖、不改业务源码，非必要不修改 Agent/OAP 核心。本项目不是 Apache SkyWalking 官方发行版。

许可证：[Apache-2.0](LICENSE)。

## 正式发布

生成器及两个插件统一在本仓库发布。普通 PR CI 仅上传 Artifacts；纯 UI 或文档 PR 仅进行 Agent 变更范围检查，不打包 Java/Go（显式 full-matrix 除外）；Horizon CI 独立按 UI 构建输入触发，正式 v* 标签同时触发两个模块。main 构建相关变更通过常规 CI 后保留 Actions Artifacts 和开发镜像，不再自动创建 GitHub Release；纯文档改动不发布。正式发布仅由新建版本 Tag 触发，版本直接取自 Tag（无需修改 POM），支持 GitHub 网页创建同名 Release，CI 复用已有 Release 并上传附件。`generator-vX.Y.Z` 标签自动发布独立生成器，`vX.Y.Z` 标签通过 Go 测试与完整九项 Java 兼容性矩阵后自动发布四个插件 JAR、五平台生成器与校验文件。Agent 和 Horizon 镜像同步发布至 GHCR（主线开发标签、正式版本标签，amd64/arm64）；Horizon 不再导出镜像压缩包，暂不做国内镜像同步。详见[发布指南](docs/release.md)。

## Agent 插件选择器

复用同一 Go 二进制的独立 `plugins` 子命令，可根据业务 JAR/WAR、POM、Maven 依赖树、Gradle runtimeClasspath 或源码 import 分析插件，生成独立的精简挂载目录。默认仅报告，保守保留未知和公共插件，不修改原有 Agent。详见[插件选择器](docs/plugin-selector.md)。
