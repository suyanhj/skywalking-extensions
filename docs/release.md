# 构建与发布

Agent/生成器构建相关 PR 和 main 提交自动构建生成器的五平台二进制；Java 插件源码合入后同时构建两个插件并执行常规 Agent 验证。构建产物位于 GitHub Actions，源码目录不提交二进制。

main 的构建相关变更（生成器、插件、Demo、构建脚本、配置、POM 或工作流）通过常规 CI 后，自动创建 `main-<构建编号>-<提交号前12位>` 预发布版本，无需手动打标签。当前 main 仅有生成器时发布五平台二进制及校验文件；两个插件合入后自动附带四个 JAR。纯文档改动不触发 main 构建或发布，PR 不发布。自动预发布不替代正式版本。

正式发布仍由 main 上的版本标签触发：

- `generator-v0.1.0`：仅发布生成器及校验文件，无需 JDK、Maven 或 Agent 构建。
- `v0.1.0`：完整项目发布。必须包含两个 Java 插件及 Demo 源码，自动执行 Go 测试和全部九项 Java 兼容性任务；全部通过后发布同次 CI 的产物。

示例（将版本换为实际版本）：

```bash
git switch main
git pull --ff-only
git tag v0.1.0
git push origin v0.1.0
```

完整 Release 包含五平台生成器、三个 Spring Event JAR（公共、5.0–5.2、5.3+）、ThreadPool Monitor JAR、SHA256SUMS。插件 JAR 保留 Agent 版本后缀，默认 Agent 版本取根 pom.xml。Demo 仅用于 CI 与联调，不作为正式发布附件。生成器可单独下载使用。配置模板保留在源码 config/ 目录，按使用文档自行配置，不作为 Release 或 CI 编译产物附件。若任何构建或兼容性测试失败，不创建正式 Release。

注意：生成器独立版本与项目完整版本使用不同标签；在两个插件合入 main 之前，不创建完整版本标签。发布前仍需人工确认完整 OAP 联调等验收项。

插件 JAR 文件名采用根 POM 的 `extension.artifact.version`（例如 `0.1.0`）和 Agent 版本，不包含 `-SNAPSHOT`；内部 Maven 坐标保留开发版限定符。修改项目版本时同步维护该属性。PR 可添加 `full-matrix` 标签触发完整矩阵（包含后续提交），未标记的 Agent 相关 PR 只跑两个生产目标，纯 UI/文档 PR 仅执行轻量范围检查；正式发布仍由标签触发，不因 PR 兼容测试而发布。
