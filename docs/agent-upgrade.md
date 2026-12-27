# Agent 升级指南

1. 使用 `SW_AGENT_VERSION=x.y.z bash scripts/build.sh` 构建候选版本，或在 Agent plugin compatibility 工作流指定候选版本。
2. 阅读上游发布说明，检查编译和测试失败原因。以准确 Agent 发行包及其重定位的 Byte Buddy 为编译依赖，不 Fork Agent、不复制 Core、不单独引入 Byte Buddy 版本。
3. 验证候选 Agent 的插件加载和真实链路：同步、异步、嵌套事件，监听器异常、无监听器及官方线程池传播。检查 Trace/Segment 引用、丢弃 Span、上下文清理和业务行为。
4. 更新根 POM 的 `skywalking.version`，对准确候选提交手动运行完整矩阵，部署匹配版本标记的产物。回滚时移除扩展或恢复上一组匹配的 Agent/插件。

CI 覆盖构建、必要单测和进程内真实 Agent 冒烟，不代表已经通过 OAP 联调。新 Agent 可能修改内部插件 API，不能只验证编译，也不能静默复用旧插件。

Spring 兼容性是独立维度，使用根 Maven profile（boot-2.3、boot-2.7、boot-3.5）及相应 JDK。Agent 构建相关 PR 常规 CI 仅跑两个生产目标及基础冒烟（真实 Agent、事件/事务/线程池、生成增强和 Demo 主流程），纯 UI/文档 PR 跳过 Java/Go 构建；手动 workflow_dispatch 选择 test_scope=full-matrix/all 或带 `full-matrix` 标签的 PR 执行完整九项 Java 兼容性矩阵（Boot --full 执行全部 Demo 场景，两个生产目标执行完整配置回归），可指定 agent_version，否则使用根 POM 默认值。发布或合并增强点、兼容逻辑、Agent/框架版本、JDK 支持变更前必须运行全矩阵，由维护者主动判断。插件选择器另有 Maven/Gradle 解析与离线输入冒烟，固定 Solo/Halo 真实项目独立按需验证（selector-integration 标签或 test_scope=selector-integration/all）。缓存及标准产物按 Agent 版本隔离；默认优先复用本地同版本镜像或拉取 `apache/skywalking-java-agent:<version>-alpine`，从未启动的临时容器复制 `/skywalking/agent`；失败回退 Apache 发行包。镜像由 Docker 校验内容摘要，记录镜像 ID 与来源；发行包通过官方 SHA-512 校验。后续校验本地 JAR 的 SHA-512，无需访问镜像仓库或 Apache。校验记录缺失或不匹配时刷新。`SW_AGENT_SOURCE=archive` 强制使用正式发行包来源，`docker` 禁止回退；`SW_AGENT_IMAGE` 可指定调用方确认版本一致的镜像。SW_AGENT_HOME 绕过该缓存，调用方自行校验。Boot 2.3/JDK 8 任务提供标准插件和配置，其他任务验证各自构建的产物，不代表对完全相同 JAR 字节进行跨环境部署验证。全部适用测试通过后才更改默认 Agent 版本。

新增 Spring 小版本时，在 Framework 兼容矩阵加入代表性稳定补丁版本。SPRING_VERSION 指定 build/smoke 测试依赖（构建时传 -Dspring.version）。保留真实生产 Boot profile，不按 Spring 小版本复制 Demo 或公共插件；事件事务适配按 5.0–5.2 与 5.3+ API 边界拆分。参见 [AGENTS.md](../AGENTS.md)。

正式完整版本由 v* 标签触发，使用根 POM 默认 Agent 版本，优先复用同提交 main 成功的标准插件产物；缺失或过期仅补一次打包，不重跑 Java 矩阵。候选 Agent 版本必须提前使用 PR/手动 CI 验证，发布不替代兼容性验收。详见[发布指南](release.md)。
