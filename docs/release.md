# 构建与发布

Agent/生成器构建相关 PR 和 main 提交自动构建生成器的五平台二进制；Java 插件源码合入后同时构建两个插件并执行常规 Agent 验证。构建产物位于 GitHub Actions，源码目录不提交二进制。

main 的构建相关变更通过常规 CI 后只保留 Actions Artifacts、GHCR 开发镜像，不再创建 `main-*` GitHub Release；已有历史预发布保留。纯文档改动不触发构建，PR 不发布。

正式发布只由 main 历史中新建的版本标签触发（GitHub `create` Tag 事件，不再同时监听 Tag push 或 Release published）：

- `generator-v0.1.0`：仅发布生成器及校验文件，无需 JDK、Maven 或 Agent 构建。
- `v0.1.0`：完整项目发布。必须包含两个 Java 插件及 Demo 源码，自动执行 Go 测试和全部九项 Java 兼容性任务；全部通过后发布同次 CI 的产物。

示例（将版本换为实际版本）：

```bash
git switch main
git pull --ff-only
git tag v0.1.0
git push origin v0.1.0
```

也可在 GitHub Releases 网页点击 Draft a new release，选择 main，创建新 Tag `v0.1.0`，标题填写同名版本，填写说明并 Publish release。CI 自动复用已有 Release，保留标题、说明和发布状态，只上传或覆盖同名构建附件；失败后可在 Actions 重跑失败任务。不要求同时手工创建 Tag 和 Release，关联已存在的 Tag 不会再次触发构建。仅支持标准数字版本 `vX.Y.Z` / `generator-vX.Y.Z`（无前导零）；完整版本必须匹配根 POM 的 `extension.artifact.version`。请单次创建一个 Tag，不移动旧 Tag。

推荐先推送 Tag 让 CI 创建 Release，测试通过前不会公开空 Release。网页直接 Publish release 会提前公开，必须等待 Actions 成功和附件完整后再使用；已启用 immutable releases 时不可向已公开 Release 补传/覆盖附件，应使用 CI 创建 Release 的方式。已有草稿会保留草稿状态，附件齐备后由维护者发布。

完整 Release 包含五平台生成器、三个 Spring Event JAR（公共、5.0–5.2、5.3+）、ThreadPool Monitor JAR、SHA256SUMS。插件 JAR 保留 Agent 版本后缀，默认 Agent 版本取根 pom.xml。Demo 仅用于 CI 与联调，不作为正式发布附件。生成器可单独下载使用。配置模板保留在源码 config/ 目录，按使用文档自行配置，不作为 Release 或 CI 编译产物附件。若 Agent 构建、兼容性测试或镜像发布失败，CI 不创建正式 Release、不上传附件；网页提前创建的 Release 不会被自动删除。

注意：生成器独立版本与项目完整版本使用不同标签；在两个插件合入 main 之前，不创建完整版本标签。发布前仍需人工确认完整 OAP 联调等验收项。

插件 JAR 文件名仅使用插件名与 Agent 版本，例如 `spring-event-5.3-plus-plugin-9.6.0.jar`；扩展版本由 Release Tag、镜像标签与根 POM 的 `extension.artifact.version` 标识，不再重复写入 JAR 文件名。内部 Maven 坐标保留开发版限定符；修改项目版本时同步维护该属性。升级时删除旧版扩展 JAR（包括 `*-plugin-<extension>-agent-<agent>.jar` 旧命名），再安装新文件，避免重复加载。已发布的历史附件不重命名。PR 可添加 `full-matrix` 标签触发完整矩阵（包含后续提交），未标记的 Agent 相关 PR 只跑两个生产目标及基础冒烟；正式 Tag、手动 CI、full-matrix 的 Boot 任务执行完整 Demo 回归及两个生产目标的完整配置验证（--full），纯 UI/文档 PR 仅执行轻量范围检查；正式发布仍由标签触发，不因 PR 兼容测试而发布。

## GHCR 镜像

Agent 与 Horizon 独立按构建输入触发主线 CI；`v0.1.0` 等与根 POM 扩展版本一致的正式标签同时触发两套工作流，`generator-v*` 仅发布生成器。PR 不推送镜像。主线不更新正式镜像标签。

| 镜像 | 主线开发标签 | 正式标签（示例 v0.1.0） |
| --- | --- | --- |
| `ghcr.io/suyanhj/skywalking-java-agent` | `9.6.0-main` | `9.6.0-0.1.0`、`9.6.0`、`latest` |
| `ghcr.io/suyanhj/skywalking-horizon-ui` | `1.1.0-main` | `1.1.0-0.1.0`、`1.1.0`、`latest` |

均包含 linux/amd64 和 linux/arm64；按完整 Git 提交号保留 `sha-<commit>` 及构建所需的架构标签。生产部署优先固定正式版本或镜像 digest；`latest`、上游版本别名和 main 标签可更新。正式标签不可重复创建或移动。

Agent 基于同版本官方 `apache/skywalking-java-agent:<version>-alpine`，复用同一次 CI 验证的四个 Java 8 兼容 JAR，预装至 `/skywalking/agent/plugins/`，追加默认扩展配置到 `/skywalking/agent/config/agent.config`，不替换官方 Agent。两个架构均检查 JAR 校验和及配置后推送。Horizon 复用固定上游及现有缓存构建和容器 smoke；不导出 Docker tar.gz，不发布 UI 压缩包。两个镜像各自通过双架构验证后才发布对应 manifest 标签。

GitHub Actions 使用本仓库 GITHUB_TOKEN 与 packages:write，无需额外镜像仓库密钥。首次推送创建 GHCR Package 后，在 Package settings 检查仓库关联、Actions 权限并手动设为 Public，验证匿名 pull；公开前可能需要登录。暂不配置 Docker Hub、国内镜像同步。GitHub Release 仍仅包含插件 JAR、生成器二进制和 SHA256SUMS；GitHub 自动生成的源码包不受本工作流控制。Agent Release 与 Horizon 工作流分别验收，正式发布后检查两者均成功。
