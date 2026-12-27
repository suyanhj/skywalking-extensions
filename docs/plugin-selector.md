# Agent 插件选择器

与增强配置生成器共享 Go 二进制，但通过独立 plugins 子命令运行。仅离线分析和生成新插件目录，不修改官方 Agent、不修改已有配置或原插件目录，不自动删除 JAR，不连接 OAP。

## 分析输入

| 输入 | 用途 |
| --- | --- |
| --lib-dir DIR | 扫描外置运行依赖目录下的所有直接 JAR（可重复），适用于普通 JAR + lib 部署 |
| --jar APP.jar | 扫描 JAR/WAR 类路径和 BOOT-INF/lib、WEB-INF/lib 内的依赖 JAR 类名，适合最终交付包 |
| --pom pom.xml | 读取直接 dependencies；支持原始 POM 或 effective POM，忽略 test/import，不把 dependencyManagement 当作实际依赖 |
| --tree dependencies.txt | Maven dependency:tree 文本中的直接与传递依赖，忽略 test |
| --gradle DIR | 调用 Gradle 解析指定项目根目录的 runtimeClasspath，支持 Groovy/Kotlin DSL |
| --module :app | Gradle 部署模块路径，默认根模块 : |
| --source DIR | 补充 Java import 证据，不解析业务调用、反射或动态加载 |

默认优先级：显式 --tree（直接读取已导出的 Maven 依赖树，不执行构建工具）→ 显式 --pom 或 --gradle，未指定则识别当前目录构建文件 → JAR/WAR 或外置 --lib-dir → 静态 POM/源码补充。当前目录同时存在两种构建文件时要求显式选择。解析成功后直接使用结果，不扫描其他输入；多 POM 的依赖树取并集。解析失败时明确告警、丢弃不完整结果，再使用显式 --jar 或 Maven target / Gradle 根模块 build/libs 中唯一的候选 JAR/WAR。Gradle 子模块回退必须显式提供 JAR/lib，避免误选其他部署模块的产物。静态 POM/源码可补充回退证据。

--no-resolve 禁止执行及自动发现 Maven/Gradle；旧 --no-maven 保留为兼容别名（原有离线用法不变）。显式 --pom 仍可静态读取，显式 --gradle 可查找已打包的根模块产物。Maven 优先使用项目/父目录 mvnw，其次 PATH 中 mvn，使用固定版本 maven-dependency-plugin 3.8.1 的 dependency:tree，不运行 package/test，输出到临时文件，包含所有 scope 后过滤 test，以保守保留 provided/system；可用 --profile prod（可重复）指定构建 profile。

Gradle 优先使用指定根目录的 gradlew，其次 PATH 中 gradle。通过临时 Groovy init script 注册独立任务，读取官方 ResolutionResult 的已解析 runtimeClasspath 坐标，不解析 DSL 文本、不下载运行依赖 JAR、不执行业务编译/打包/测试；Gradle 本身可能下载 Wrapper、构建插件及依赖元数据。根模块默认为 :；聚合工程用 --module :application 等指定实际部署模块。未解析依赖、检测到的本地文件依赖或跨 included build 的依赖会拒绝使用不完整的依赖图，回退实际部署包。标准 Java runtimeClasspath 排除测试、compileOnly；外置容器及动态加载场景需提供完整部署证据或 --keep。使用支持 ResolutionResult.rootComponent 的现代 Gradle，CI 固定验证 Gradle 9.8.0/JDK 21；更早版本未经验证。

自动解析会执行可信项目的构建脚本并使用构建工具自身的仓库、BOM、版本冲突处理和缓存，可能访问网络。仅对可信项目使用自动模式；Windows 批处理路径含 shell 特殊字符时回退，可手工导出 --tree 或提供部署包。手动导出示例：

```bash
mvn help:effective-pom -Doutput=effective-pom.xml
mvn dependency:tree -DoutputType=text -Dverbose=false -DoutputFile=dependencies.txt
# 多模块合并输出可加 -DappendOutput=true，先删除旧文件
```

选择器二进制无需 Maven、Gradle 或 JDK 即可离线运行；自动解析需要对应构建工具及兼容的 JDK。多模块项目应提供实际部署模块的最终包和依赖树，而非仅聚合 POM；只有未经过构建工具成功解析的普通 POM、源码或 thin JAR 不允许生成裁剪目录。

## 使用

```bash
 # 在 Maven/Gradle 根项目目录中直接运行（默认报告）
enhance-generator plugins --agent /opt/skywalking-agent

# 指定部署模块、Profile 和回退包
enhance-generator plugins --agent /opt/skywalking-agent \
  --pom service/pom.xml --profile prod --jar service/target/app.jar --dry-run

# Gradle 多模块项目：指定根目录及实际部署模块
enhance-generator plugins --agent /opt/skywalking-agent \
  --gradle ./halo --module :application --dry-run

# 无需构建工具，直接分析部署包
enhance-generator plugins --agent /opt/skywalking-agent \
  --no-resolve --jar app.jar --dry-run

enhance-generator plugins --agent /opt/skywalking-agent \
  --tree dependencies.txt --jar app.jar \
  --keep '*jdk-threading-plugin*' \
  --keep '*jdk-threadpool-plugin*' \
  --keep '*mybatis-3.x-plugin*' \
  --output /opt/skywalking-agent/plugins-lite
```

不指定 --output 或指定 --dry-run 只输出报告。--keep 是显式保留或启用的 JAR 文件名 glob，可重复指定；不存在的模式报错。同名 JAR 优先使用已启用的 plugins 副本。optional-plugins、bootstrap-plugins 默认不启用，报告中匹配的可选插件需人工确认后使用 --keep。

| 报告 | 含义 |
| --- | --- |
| KEEP | 已识别需要、显式保留，或未映射/公共依赖（保守保留） |
| OMIT | 已映射的组件在给定运行依赖中未发现证据，候选裁剪项 |
| REVIEW | 输入不完整，不能据此排除 |
| OPTIONAL | 可选目录中发现对应组件，尚未启用 |
| INACTIVE | 未启用的可选/Bootstrap 插件 |

初始规则基于 Agent 9.6.0 常见组件系列，覆盖 Spring MVC/WebFlux、Tomcat、MySQL、PostgreSQL、Redis 客户端、MyBatis、HTTP 客户端、消息队列、Dubbo、gRPC 等。优先利用 Maven/Gradle 已解析的准确版本选择 9.6.0 官方插件变体（见下表）；未覆盖的组件仍按组件族识别。只有所需版本对应的 JAR 已启用或通过 --keep 显式选择时，才裁剪其他已核对的版本变体。未识别版本、其他 Agent 版本 JAR、公共 JAR、多个实际版本对应的变体均保守保留，由官方 Witness 机制判断实际增强。自研及未识别插件默认保留。启用 optional/bootstrap 需了解其全局增强范围；已启用的此类插件如果位于 plugins 目录则按正常规则处理。

## 版本级选择（Agent 9.6.0）

| 构建工具实际解析的组件 | 选择的官方插件变体（省略 apm- 前缀及 Agent 版本后缀） |
| --- | --- |
| MySQL Connector 5 / 6 / 8 | mysql-5.x / 6.x / 8.x-plugin |
| OkHttp 2 / 3 / 4 | okhttp-2.x / 3.x / 4.x-plugin |
| Jedis 2–3 / 4 | jedis-2.x-3.x / jedis-4.x-plugin |
| Lettuce 5.x、6.0–6.4 / 6.5–6.7 | lettuce-5.x-6.4.x / lettuce-6.5.x-plugin |
| Spring MVC 3 / 4 / 5 / 6 | springmvc-annotation-3.x / 4.x / 5.x / 6.x-plugin |
| Tomcat 7–9 / 10 | tomcat-7.x-8.x / tomcat-10x-plugin |

规则依据 [官方 9.6.0 支持列表](https://github.com/apache/skywalking-java/blob/v9.6.0/docs/en/setup/service-agent/java-agent/Supported-list.md)、各模块 POM 和 [官方插件测试版本清单](https://github.com/apache/skywalking-java/tree/v9.6.0/test/plugin/scenarios)。这是版本族选择规则，不代表每个 patch 版本均已测试。仅 Maven/Gradle 解析成功或显式导入 Maven 依赖树时启用版本级裁剪；JAR/lib/POM/源码回退只做组件级推荐。未验证的版本族不推断；显式 --keep 优先。Spring MVC 6 等可选插件仍须显式启用。

## 生成与启动

使用 --agent 本地来源时，输出必须是 Agent 安装目录下一个不存在的直接子目录，禁止覆盖 plugins、activations、config 等原目录。选择器复制 KEEP JAR，不删除原文件。先审核报告再生成，并用真实业务验证入口、出站、异步传播、数据库/MQ 等链路：

```bash
export SW_MOUNT_FOLDERS=plugins-lite,activations
java -javaagent:/opt/skywalking-agent/skywalking-agent.jar -jar app.jar
```

回滚只需恢复原挂载配置（官方默认 plugins,activations），重启 JVM。activations 原样保留。使用自定义 plugin.mount 的环境需将原有额外目录和运行时要求人工纳入部署，工具只分析标准 plugins、optional-plugins、bootstrap-plugins。每次重新生成使用新的目录名，不覆盖已有目录。

静态证据并非实际运行使用清单：动态加载、外置容器、外部 classpath、shade/relocation、自定义 ClassLoader 或未输入的部署依赖可能缺失。依赖树和最终包应覆盖全部实际运行依赖；不确定的组件用 --keep 保留。选择器不保证全量插件覆盖或启动加速，收益须对相同业务/JDK/资源配置实测。

## Jenkins / Docker 镜像来源

Jenkins 无需预装 Agent。使用 `--agent-image` 读取已有镜像（本地不存在时 Docker 自动拉取），默认内部路径为 `/skywalking/agent`，自定义镜像可用 `--agent-path` 指定。与 `--agent` 互斥。工具执行 docker create、docker cp、docker rm -v，**不启动容器、不修改镜像**；退出清理临时 Agent 文件，正常提取或复制失败后均尝试删除临时容器。镜像模式允许在 Jenkins 工作目录下生成独立插件目录（父目录须存在、输出目录须不存在），只包含所选 JAR，不包含 Agent 核心和配置。

```bash
# 在业务项目中执行，优先使用构建工具解析的依赖
AGENT_IMAGE=ghcr.io/suyanhj/skywalking-java-agent:9.6.0-0.1.1
enhance-generator plugins --agent-image "$AGENT_IMAGE" --dry-run
enhance-generator plugins --agent-image "$AGENT_IMAGE" \\
  --keep '*mybatis-3.x-plugin*' --output target/plugins-lite
```

也支持官方 `apache/skywalking-java-agent:9.6.0-alpine`。已有 Maven 依赖树时可指定 --tree，无需构建工具时可指定 --no-resolve --jar。若镜像私有，先通过 Jenkins 现有凭据执行 docker login，不向选择器传入仓库密码。使用可信且固定版本的镜像，最好固定 digest，并确保构建业务镜像时使用同一 Agent 来源，防止 JAR 与 Agent 核心不一致。

业务 Dockerfile（示例，保留原有启动参数）：

```dockerfile
ARG AGENT_IMAGE=ghcr.io/suyanhj/skywalking-java-agent:9.6.0-0.1.1
FROM ${AGENT_IMAGE} AS agent
FROM eclipse-temurin:21-jre
COPY --from=agent /skywalking/agent /opt/skywalking-agent
COPY target/plugins-lite/ /opt/skywalking-agent/plugins-lite/
ENV SW_MOUNT_FOLDERS=plugins-lite,activations
COPY target/app.jar /app.jar
ENTRYPOINT ["java","-javaagent:/opt/skywalking-agent/skywalking-agent.jar","-jar","/app.jar"]
```

镜像模式不会生成完整 Agent，也不自动构建/发布业务镜像。上述方式保留原 plugins 与 activations，启动时只加载 plugins-lite，可通过恢复挂载目录回滚。它优化加载范围，不以缩小镜像体积为目标。若目标目录已存在，请由 Jenkins 清理自己的旧构建产物或使用新目录；工具不覆盖已有文件。


## 外置依赖目录与 CI

```bash
enhance-generator plugins --agent-image "$AGENT_IMAGE" --no-resolve \\
  --jar app.jar --lib-dir lib --output target/plugins-lite
```

`--lib-dir` 可以重复使用；每个目录应包含实际部署的依赖 JAR，不要传整个 ~/.m2/repository。目录为空或 JAR 损坏时报错。构建工具成功时仍优先使用解析结果；若要直接扫描部署目录，指定 --no-resolve（不指定 --tree）。报告统计默认 plugins 目录与计划加载的插件数、JAR 字节总量和净减少比例，不含 activations；REVIEW 项按保留计算，显式启用的额外插件计入计划总量。这是加载候选统计，不代表启动耗时或整个镜像体积。

日常 PR CI 对两个 Boot Demo 验证真实 Maven 自动解析、Fat JAR 回退；现有双架构 Agent 镜像测试保留。PR 的 selector-integration 标签或手动 test_scope=selector-integration/all 执行 Solo v4.4.0（固定 commit f382dd973e78e324b60bfb903bd3a5dfae1e6d54）验证，使用 JDK 11、ci Profile，不构建或启动 Solo。先自动解析 Maven，再通过同版本 Maven Dependency Plugin copy-dependencies 获得实际运行库，离线扫描 lib，比较组件覆盖和所选插件差异，输出报告为 CI Artifact。外部项目的源码和依赖不随项目发布。

CI Maven 缓存路径为 ~/.m2/repository，按 Boot/Spring/Java 测试目标及 POM hash 区分 key，并回退同目标旧缓存、标准打包/Boot 2.3 公共依赖缓存或原 setup-java 缓存，Solo 使用独立缓存。仅遇到明确 HTTP 429 才最多重试两次（间隔 30/60 秒），清理负缓存 .lastUpdated 而不删除已下载依赖；普通编译或测试失败直接退出。不强制 offline、不改变依赖版本、不默认切换第三方 Maven 镜像。缓存和重试无法保证彻底消除首次下载限流；Jenkins 可复用持久化 Maven 本地仓库或企业 Nexus/Artifactory 代理。


Gradle 日常 PR CI 使用本地合成仓库的最小混合 Groovy/Kotlin 多模块工程，验证传递依赖、版本冲突、测试 scope 排除及未解析依赖拒绝，不下载测试项目运行库。PR 的 selector-integration 标签或手动 test_scope=selector-integration/all 额外验证 Halo v2.27.4（固定 commit 5a63f78a726e0ebe127edc32ea88d31e7adbc8d2），JDK 21、Gradle Wrapper 9.8.0、:application 模块；与固定 SHA-256 的同版本官方发布 JAR 对照，上传报告，不编译或启动 Halo/前端。Gradle 使用 gradle/actions/setup-gradle 缓存 Gradle User Home（含依赖元数据、构建插件和 Wrapper 分发）；Halo Release JAR 独立按版本及摘要缓存。CI 对明确 HTTP 429 使用同一有界重试逻辑，Gradle 不清理 Maven 缓存。首次下载仍可能限流。

main 与正式 Tag 均不再执行选择器集成测试；应在 PR 或手动 CI 提前完成所需验证。仅发布镜像时仍核对安装的插件 JAR 和配置。
