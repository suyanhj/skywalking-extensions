# 仓库开发规范

- 当前主分支仅包含独立增强配置生成器。Spring Event、ThreadPool Monitor 在独立开发 PR 中，Span Grouping 暂缓。
- 生成器采用纯 Go CLI，只转换官方 Spring Annotation 和 Customize Enhance 配置，不读取 Agent 或其他插件状态，不实现运行时增强。
- 部署环境固定，按实际需求保持简洁。原生官方配置可独立使用，不增加全局冲突检查或配置漂移检测。
- 复用官方能力，不修改业务代码、Agent/OAP 核心。插件须保留 Java 8 兼容性、采样、Span 上限及引用关系。
- CI 只做必要验证，构建产物不提交源码目录。main 构建相关变更通过常规 CI 后自动创建预发布版本；正式完整版本必须包含两个插件并通过完整兼容性矩阵。
- 文档统一中文，使用合成示例，不提交私有部署标识、业务数据或凭据。在功能分支开发并审查后合并。
- 阅读[设计说明](docs/design.md)和[发布指南](docs/release.md)。
