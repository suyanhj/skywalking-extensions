# SkyWalking Extensions

独立 Apache SkyWalking 扩展与离线配置工具，不属于官方发行版。

## 当前主分支

| 模块 | 状态 |
| --- | --- |
| Enhance Generator | 已实现，独立 Go 命令行工具 |
| Spring Event Plugin | 独立开发 PR，待验收合入 |
| ThreadPool Monitor Plugin | 独立开发 PR，待验收合入 |
| Span Grouping | 暂缓 |

生成器扫描业务 JAR、WAR 或 class 目录，将简化 YAML 转换为官方 Customize Enhance（默认）及兼容模式 Spring Annotation 插件配置。运行时无需 Go、JDK、Maven 或 Agent。

## 使用

从 [GitHub Actions](https://github.com/suyanhj/skywalking-extensions/actions) 或 [Releases](https://github.com/suyanhj/skywalking-extensions/releases) 下载对应平台二进制，复制 `config/enhance.example.yml` 修改规则。

```bash
chmod +x enhance-generator-linux-amd64
./enhance-generator-linux-amd64 --jar business.jar --config enhance.yml --dry-run
./enhance-generator-linux-amd64 --jar business.jar --config enhance.yml --output generated
```

从源码构建（仅需要 Go 1.23+）：

```bash
bash scripts/build-generator.sh
```

生成器输出 customize_enhance.xml、agent.properties 和 plugins.list。详见[生成器指南](docs/enhance-generator.md)。

## 自动构建与发布

main 构建相关变更通过常规 CI 后自动创建 `main-<构建编号>-<提交号>` 预发布版本，发布五平台生成器及校验文件；两插件合入后同时发布两个 JAR。纯文档改动不发布。推送 `generator-v*` 标签发布正式独立工具；推送 `v*` 标签执行完整兼容性矩阵并正式发布。详见[发布指南](docs/release.md)。

## 设计

部署环境固定，保持模块独立，不修改业务代码，不扩展官方插件运行时能力。见[设计说明](docs/design.md)。许可证 Apache-2.0。
