# 构建与发布

普通 PR 和 main 提交自动构建生成器的五平台二进制；Java 插件源码合入后同时构建两个插件并执行常规 Agent 验证。构建产物位于 GitHub Actions，源码目录不提交二进制。

正式发布由 main 上的版本标签触发，不为每次提交自动创建 Release：

- `generator-v0.1.0`：仅发布生成器及校验文件，无需 JDK、Maven 或 Agent 构建。
- `v0.1.0`：完整项目发布。必须包含两个 Java 插件及 Demo 源码，自动执行 Go 测试和全部九项 Java 兼容性任务；全部通过后发布同次 CI 的产物。

示例（将版本换为实际版本）：

```bash
git switch main
git pull --ff-only
git tag v0.1.0
git push origin v0.1.0
```

完整 Release 包含五平台生成器、Spring Event JAR、ThreadPool Monitor JAR、SHA256SUMS。插件 JAR 保留 Agent 版本后缀，默认 Agent 版本取根 pom.xml。Demo 仅用于 CI 与联调，不作为正式发布附件。生成器可单独下载使用。配置模板保留在源码 config/ 目录，按使用文档自行配置，不作为 Release 或 CI 编译产物附件。若任何构建或兼容性测试失败，不创建正式 Release。

注意：生成器独立版本与项目完整版本使用不同标签；在两个插件合入 main 之前，不创建完整版本标签。发布前仍需人工确认完整 OAP 联调等验收项。
