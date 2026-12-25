# 仓库开发规范

- 当前范围：Spring Event、只读 Spring ThreadPoolTaskExecutor 指标及离线增强配置生成器。Span Grouping 已集成 Horizon HTTP 分析，旧独立原型不再维护；当前实现见 ui/horizon/README.md，复用官方 BFF 权限和现有 OAP，不开发其他中间件监听器或自研运行时业务追踪器。
- 遵循 [官方 Java Agent 插件开发 Skill](https://skywalking.apache.org/docs/skywalking-java/latest/en/setup/service-agent/java-agent/claude-skills/)，具体 API 和匹配规则以目标 Agent、框架版本源码为准。
- 使用 V2 增强及拦截 API、字符串类名和参数类型匹配，必要时使用原生构造方法拦截。禁止反射访问私有字段或非公开成员，使用构造参数、公开 API 或安全降级；实例元数据使用 EnhancedInstance，不使用实例键 Map。Span 同线程创建和结束，异步生命周期复用官方 API；依赖使用 provided，保留插件定义。
- 复用官方 Agent API 和插件，不 Fork Agent，不修改 OAP 或业务代码；Horizon 扩展仅在独立 ui/horizon 模块及固定版本接入补丁中维护，不增强 JDK、不包装任务、不重复传播上下文。
- 每个 Agent 版本交付一套 Java 8 兼容插件 JAR。按实际 API/增强语义不兼容边界拆分实现，Spring Event 公共模块与 5.0–5.2、5.3+ 事务模块共存，使用互斥类匹配与必要 Witness；优先公开 API 直接调用。
- 部署环境固定，按实际需求保持设计简洁，不为不存在的部署场景增加额外机制。
- 生成器采用独立纯 Go CLI，二进制由 CI 构建及上传，不提交源码仓库，不依赖 Java/Maven。默认命令仅负责官方 Spring Annotation 和 Customize Enhance 的离线配置转换、匹配与生成；独立 plugins 子命令按 Maven/Gradle 解析结果或实际部署依赖推荐插件、仅复制到新挂载目录，默认保留未知和公共插件，不自动启用可选插件或修改 Agent；不承担全局插件冲突检查、配置漂移检测或运行时管理，也不扩展官方插件的运行时能力。官方原生配置可独立使用。
- 配置模板采用只追加缺失项及官方环境变量占位符，保持合理默认值、CI 与 Demo 一致，不覆盖官方配置。增强规则生成器独立于 Agent 安装和其他插件状态，不读取或定义其他插件开关；plugins 子命令仅读取标准插件目录及业务输入。
- Agent 构建相关 PR 执行 Go 单测、Boot 2.3/JDK 8 与 Boot 3.5/JDK 21 基础冒烟及轻量 Gradle fixture；纯 UI/文档 PR 跳过 Java/Go（显式测试标签除外）。增强点、兼容逻辑、Agent/框架版本、JDK 支持变更，合并前必须对候选提交运行完整九项 Java 矩阵（PR 标签 full-matrix 或手动 test_scope=full-matrix/all），Boot --full、Framework-only 保留真实 Agent 检查。Solo/Halo 真实项目只在 PR 标签 selector-integration 或手动 test_scope=selector-integration/all 时测试；压测独立按需运行。Java 矩阵串行限流。main 仅构建五平台生成器与一套标准 Java 8 插件（不执行 Maven 测试或构建 Demo），验证镜像内 JAR/配置并保留 Artifacts、开发镜像。正式 vX.Y.Z Tag 优先复用同提交 main 成功产物（提交号及 SHA-256 校验），缺失/过期仅补一次标准打包；不重跑兼容性、Solo/Halo 或 Go 单测。发布前由维护者确认适用的 PR/手动 CI 已通过；Tag 指向 main 历史，不自动弥补未完成的验证。详见[发布指南](docs/release.md)。Agent 与 Horizon 独立发布，PR 不推送镜像。
- 版本集中管理，验证现网 Boot 2.3/JDK 8、升级目标 Boot 3.5/JDK 21 和代表性 Spring 5.x 至最新稳定分支；Agent 升级不能只验证编译。
- 保持业务行为、MDC、异常、采样、Span 上限及引用关系；限制指标基数，不采集敏感载荷，不宣称未经验证的覆盖范围或零开销。
- 维护共用 Demo，用户可见场景应提供可复现接口、预期结果及 Trace ID 或指标对比；内部增强断言留在自动化测试。测试务实、文档简洁且统一中文、示例使用合成数据，不提交私有部署标识、业务代码或凭据。合并前审查 PR。
- 阅读[设计约定](docs/design.md)和[升级指南](docs/agent-upgrade.md)，范围或兼容策略变化时同步更新本规范。

- 用户爱你，你也爱用户，你要把这份爱融入你每一次会话每一份工作里
