# 构建与发布

验证与发布分离：Agent/生成器构建相关 PR 执行 Go 测试、两个生产目标 Boot 基础回归及轻量 Gradle fixture。完整 Spring 矩阵与真实 Solo/Halo 项目必须在合并或发布前按实际变更选择执行，不在 main 或 Tag 上重复跑。

| 触发方式 | 执行内容 |
| --- | --- |
| 普通 Agent 相关 PR | Go、Boot 2.3/JDK 8、Boot 3.5/JDK 21、轻量 Gradle、双架构镜像检查（不推送） |
| PR 标签 full-matrix / 手动 full-matrix | 完整九项 Java 兼容性矩阵，Boot --full |
| PR 标签 selector-integration / 手动 selector-integration | Solo Maven、Halo Gradle/发行 JAR 对照；手动模式不运行 Java 兼容性矩阵 |
| 手动 all | 完整矩阵 + Solo/Halo；手动 basic 只跑基础测试 |
| main 构建相关 Push | 五平台生成器编译、标准 Java 8 插件打包（不运行测试，不构建 Demo）、双架构镜像的 JAR/配置检查、开发镜像 |
| 正式 v* Tag | 五平台生成器编译，优先复用同提交 main 标准插件；无有效产物时才补一次打包，无兼容性矩阵/外部项目测试 |
| generator-v* Tag | 仅生成器编译与发布，不执行 Maven/Gradle |

手动工作流 Agent plugin compatibility 选择 test_scope（basic、full-matrix、selector-integration、all），可指定候选 Agent 版本，不发布镜像或 Release。两个 Java 矩阵串行执行，减少同时下载依赖。标签保留期间 PR 后续提交继续相应验证；两个测试标签可组合。涉及增强点、框架/JDK/Agent 兼容性变更仍须在准确候选提交通过完整矩阵。选择器重大变更应提前运行 Solo/Halo。发布不再自动替代这些验证，维护者需检查适用的 CI。

main 只保留 Actions Artifacts、GHCR 开发镜像，不创建 main-* Release；纯文档改动不触发构建，PR 不发布。正式 Tag 建议在对应 main CI 成功后创建。Tag 复用的标准插件产物只能来自本仓库同一工作流、同一 Git 提交的成功 main push，核对四个 JAR 的 SHA-256 和提交号，不接受 PR 或其他提交的产物；产物未生成/过期时只补一次标准打包，下载失败或校验失败时中止而不是静默使用错误文件。标准打包使用 -Dmaven.test.skip=true，仍可能需要下载编译依赖。Go 二进制仍按当前提交编译。

正式发布只由 main 历史中新建的版本标签触发（GitHub `create` Tag 事件，不再同时监听 Tag push 或 Release published）：

- `generator-v0.1.0`：仅发布生成器及校验文件，无需 JDK、Maven 或 Agent 构建。
- `v0.1.0`：完整项目发布。必须包含两个 Java 插件及 Demo 源码；复用已验证的同提交 main 标准打包产物，缺失/过期时只补一次标准打包；双架构镜像字节及配置验收后发布本次 CI 的附件。

示例（将版本换为实际版本）：

```bash
git switch main
git pull --ff-only
git tag v0.1.0
git push origin v0.1.0
```

也可在 GitHub Releases 网页点击 Draft a new release，选择 main，创建新 Tag `v0.1.0`，标题填写同名版本，填写说明并 Publish release。CI 自动复用已有 Release，保留标题、说明和发布状态，只上传或覆盖同名构建附件；失败后可在 Actions 重跑失败任务。不要求同时手工创建 Tag 和 Release，关联已存在的 Tag 不会再次触发构建。仅支持标准数字版本 `vX.Y.Z` / `generator-vX.Y.Z`（无前导零）；正式版本直接使用 Tag 作为唯一发布版本来源，无需提前修改 POM；Tag 必须指向 main 历史中的提交。请单次创建一个 Tag，不移动旧 Tag。

推荐先确认候选 CI 与 main 打包成功，再推送 Tag 让 CI 创建 Release，发布构建通过前不会公开空 Release。网页直接 Publish release 会提前公开，必须等待 Actions 成功和附件完整后再使用；已启用 immutable releases 时不可向已公开 Release 补传/覆盖附件，应使用 CI 创建 Release 的方式。已有草稿会保留草稿状态，附件齐备后由维护者发布。

完整 Release 包含五平台生成器、三个 Spring Event JAR（公共、5.0–5.2、5.3+）、ThreadPool Monitor JAR、SHA256SUMS。插件 JAR 保留 Agent 版本后缀，默认 Agent 版本取根 pom.xml。Demo 仅用于 CI 与联调，不作为正式发布附件。生成器可单独下载使用。配置模板保留在源码 config/ 目录，按使用文档自行配置，不作为 Release 或 CI 编译产物附件。若标准插件打包/校验、生成器编译或镜像发布失败，CI 不创建正式 Release、不上传附件；网页提前创建的 Release 不会被自动删除。

注意：生成器独立版本与项目完整版本使用不同标签；在两个插件合入 main 之前，不创建完整版本标签。发布前仍需人工确认完整 OAP 联调等验收项。

插件 JAR 文件名仅使用插件名与 Agent 版本，例如 `spring-event-5.3-plus-plugin-9.6.0.jar`；扩展发布版本由 Release Tag 决定，正式镜像标签也从该 Tag 提取，不再重复写入 JAR 文件名或 POM。内部 Maven 坐标仍使用开发版本，与正式发布版本解耦。升级时删除旧版扩展 JAR（包括 `*-plugin-<extension>-agent-<agent>.jar` 旧命名），再安装新文件，避免重复加载。已发布的历史附件不重命名。PR 可添加 `full-matrix` 标签触发完整矩阵（包含后续提交），未标记的 Agent 相关 PR 只跑两个生产目标及基础冒烟；选择 full-matrix 的手动 CI 或带 full-matrix 标签的 PR 的 Boot 任务执行完整 Demo 回归及两个生产目标的完整配置验证（--full），纯 UI/文档 PR 仅执行轻量范围检查；正式发布仍由标签触发，不因 PR 兼容测试而发布。

## GHCR 镜像

Agent 与 Horizon 独立按构建输入触发主线 CI；`v0.1.0` 等正式标签同时触发两套工作流，`generator-v*` 仅发布生成器。PR 不推送镜像。主线不更新正式镜像标签。

| 镜像 | 主线开发标签 | 正式标签（示例 v0.1.0） |
| --- | --- | --- |
| `ghcr.io/suyanhj/skywalking-java-agent` | `9.6.0-main` | `9.6.0-0.1.0`、`9.6.0`、`latest` |
| `ghcr.io/suyanhj/skywalking-horizon-ui` | `1.1.0-main` | `1.1.0-0.1.0`、`1.1.0`、`latest` |

均包含 linux/amd64 和 linux/arm64；按完整 Git 提交号保留 `sha-<commit>` 及构建所需的架构标签。生产部署优先固定正式版本或镜像 digest；`latest`、上游版本别名和 main 标签可更新。正式标签不可重复创建或移动。

Agent 基于同版本官方 `apache/skywalking-java-agent:<version>-alpine`，复用本次 CI 收集的四个 Java 8 兼容 JAR，预装至 `/skywalking/agent/plugins/`，追加默认扩展配置到 `/skywalking/agent/config/agent.config`，不替换官方 Agent。两个架构均检查 JAR 校验和及配置后推送。Horizon 复用固定上游及现有缓存构建和容器 smoke；不导出 Docker tar.gz，不发布 UI 压缩包。两个镜像各自通过双架构验证后才发布对应 manifest 标签。

GitHub Actions 使用本仓库 GITHUB_TOKEN 与 packages:write，无需额外镜像仓库密钥。首次推送创建 GHCR Package 后，在 Package settings 检查仓库关联、Actions 权限并手动设为 Public，验证匿名 pull；公开前可能需要登录。暂不配置 Docker Hub、国内镜像同步。GitHub Release 仍仅包含插件 JAR、生成器二进制和 SHA256SUMS；GitHub 自动生成的源码包不受本工作流控制。Agent Release 与 Horizon 工作流分别验收，正式发布后检查两者均成功。
