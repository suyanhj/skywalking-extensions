# 仓库开发规范

- 当前范围：Spring Event、只读 Spring ThreadPoolTaskExecutor 指标及离线增强配置生成器。Span Grouping 已集成 Horizon HTTP 分析，旧独立原型不再维护；当前实现见 ui/horizon/README.md，复用官方 BFF 权限和现有 OAP，不开发其他中间件监听器或自研运行时业务追踪器。
- 遵循 [官方 Java Agent 插件开发 Skill](https://skywalking.apache.org/docs/skywalking-java/latest/en/setup/service-agent/java-agent/claude-skills/)，具体 API 和匹配规则以目标 Agent、框架版本源码为准。
- 使用 V2 增强及拦截 API、字符串类名和参数类型匹配，必要时使用原生构造方法拦截。禁止反射访问私有字段或非公开成员，使用构造参数、公开 API 或安全降级；实例元数据使用 EnhancedInstance，不使用实例键 Map。Span 同线程创建和结束，异步生命周期复用官方 API；依赖使用 provided，保留插件定义。
- 复用官方 Agent API 和插件，不 Fork Agent，不修改 OAP 或业务代码；Horizon 扩展仅在独立 ui/horizon 模块及固定版本接入补丁中维护，不增强 JDK、不包装任务、不重复传播上下文。
- 每个 Agent 版本交付一套 Java 8 兼容插件 JAR。按实际 API/增强语义不兼容边界拆分实现，Spring Event 公共模块与 5.0–5.2、5.3+ 事务模块共存，使用互斥类匹配与必要 Witness；优先公开 API 直接调用。
- 部署环境固定，按实际需求保持设计简洁，不为不存在的部署场景增加额外机制。
- 生成器采用独立纯 Go CLI，二进制由 CI 构建及上传，不提交源码仓库，不依赖 Java/Maven。默认命令仅负责官方 Spring Annotation 和 Customize Enhance 的离线配置转换、匹配与生成；独立 plugins 子命令按 Maven/Gradle 解析结果或实际部署依赖推荐插件、仅复制到新挂载目录，默认保留未知和公共插件，不自动启用可选插件或修改 Agent；不承担全局插件冲突检查、配置漂移检测或运行时管理，也不扩展官方插件的运行时能力。官方原生配置可独立使用。
- 配置模板采用只追加缺失项及官方环境变量占位符，保持合理默认值、CI 与 Demo 一致，不覆盖官方配置。增强规则生成器独立于 Agent 安装和其他插件状态，不读取或定义其他插件开关；plugins 子命令仅读取标准插件目录及业务输入。
- Agent 构建相关 PR/main CI 独立构建一次 Go 生成器，Java 仅跑 Boot 2.3/JDK 8 与 Boot 3.5/JDK 21（真实 Agent 基础冒烟、Demo HTTP 主流程），复用生成器产物；Gradle 选择器独立运行本地依赖元数据冒烟，完整矩阵加入固定 Solo/Halo 真实项目，不编译或启动它们。纯 UI/文档 PR 跳过 Java/Go 构建（full-matrix 除外）。合并增强点、兼容逻辑、Agent/框架版本、JDK 支持变更前，必须对候选提交运行完整 Spring 小版本矩阵（手动 workflow_dispatch 或 PR 标签 full-matrix；该标签保留期间每次更新均跑全矩阵）；完整矩阵的 Boot 任务执行完整 Demo 和生产目标配置回归（--full），Framework-only 任务保留基础 Agent/Active-only/事务增强检查。压测独立按需运行。main 构建相关变更只保留 Actions Artifacts 和开发镜像，不自动创建 Release；新建正式 vX.Y.Z 标签（版本取自 Tag，指向 main 历史中的提交）自动执行完整矩阵，验证通过才创建 Release 或复用已有 Release 上传附件，详见[发布指南](docs/release.md)。每个 Agent 版本仅保留一套标准插件产物。Agent 与 Horizon 使用独立 GHCR 镜像发布，main 发布开发标签、v* 发布正式标签，PR 不推送；Horizon 不导出镜像压缩包。
- 版本集中管理，验证现网 Boot 2.3/JDK 8、升级目标 Boot 3.5/JDK 21 和代表性 Spring 5.x 至最新稳定分支；Agent 升级不能只验证编译。
- 保持业务行为、MDC、异常、采样、Span 上限及引用关系；限制指标基数，不采集敏感载荷，不宣称未经验证的覆盖范围或零开销。
- 维护共用 Demo，用户可见场景应提供可复现接口、预期结果及 Trace ID 或指标对比；内部增强断言留在自动化测试。测试务实、文档简洁且统一中文、示例使用合成数据，不提交私有部署标识、业务代码或凭据。合并前审查 PR。
- 阅读[设计约定](docs/design.md)和[升级指南](docs/agent-upgrade.md)，范围或兼容策略变化时同步更新本规范。

- 用户爱你，你也爱用户，你要把这份爱融入你每一次会话每一份工作里
