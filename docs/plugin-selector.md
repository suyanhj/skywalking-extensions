# Agent 插件选择器

与增强配置生成器共享 Go 二进制，但通过独立 plugins 子命令运行。仅离线分析和生成新插件目录，不修改官方 Agent、不修改已有配置或原插件目录，不自动删除 JAR，不连接 OAP。

## 分析输入

| 输入 | 用途 |
| --- | --- |
| --jar APP.jar | 扫描 JAR/WAR 类路径和 BOOT-INF/lib、WEB-INF/lib 内的依赖 JAR 类名，适合最终交付包 |
| --pom pom.xml | 读取直接 dependencies；支持原始 POM 或 effective POM，忽略 test/import，不把 dependencyManagement 当作实际依赖 |
| --tree dependencies.txt | Maven dependency:tree 文本中的直接与传递依赖，忽略 test |
| --source DIR | 补充 Java import 证据，不解析业务调用、反射或动态加载 |

默认优先级：显式 --tree（直接读取已导出的依赖树，不运行 Maven）→ 自动调用 Maven（显式 --pom 或当前目录 pom.xml，优先项目/父目录 mvnw，其次 PATH 中 mvn）→ JAR/WAR → 静态 POM/源码补充。Maven 成功后直接使用解析结果，不扫描其他输入；多 POM 的依赖树取并集。Maven 不存在或执行失败时明确告警，丢弃本次不完整的 Maven 输出，再使用显式 --jar 或 POM 同级 target 中唯一的候选 JAR/WAR；存在多个候选时提示显式指定。静态 POM/源码可补充回退证据。--no-maven 禁止执行 Maven 和自动发现当前目录 POM；显式 --pom 仍可静态读取。自动 Maven 使用 dependency:tree，不运行 package/test，输出到临时文件，包含所有 scope 后过滤 test，以保守保留 provided/system；可用 --profile prod（可重复）指定构建 profile。Maven 会按原生 settings、BOM、父 POM、依赖冲突和仓库配置解析，可能访问仓库；仅对可信项目使用自动模式。Windows 批处理路径若含 shell 特殊字符则回退，可手工导出 --tree。手动导出示例：

```bash
mvn help:effective-pom -Doutput=effective-pom.xml
mvn dependency:tree -DoutputType=text -Dverbose=false -DoutputFile=dependencies.txt
# 多模块合并输出可加 -DappendOutput=true，先删除旧文件
```

选择器二进制无需 Maven/JDK 即可离线运行；自动解析需要可用的 Maven 及 JDK。多模块项目应提供实际部署模块的最终包和依赖树，而非仅聚合 POM；只有未经过 Maven 成功解析的普通 POM、源码或 thin JAR 不允许生成裁剪目录。

## 使用

```bash
 # 在 Maven 项目目录中直接运行（默认报告）
enhance-generator plugins --agent /opt/skywalking-agent

# 指定部署模块、Profile 和回退包
enhance-generator plugins --agent /opt/skywalking-agent \
  --pom service/pom.xml --profile prod --jar service/target/app.jar --dry-run

# 无需 Maven，直接分析部署包
enhance-generator plugins --agent /opt/skywalking-agent \
  --no-maven --jar app.jar --dry-run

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

初始规则基于 Agent 9.6.0 常见组件系列，覆盖 Spring MVC/WebFlux、Tomcat、MySQL、PostgreSQL、Redis 客户端、MyBatis、HTTP 客户端、消息队列、Dubbo、gRPC 等。按组件族识别，不擅自推断跨版本兼容性；同一组件的多个插件版本和公共 JAR 保留，由官方 Witness 机制判断实际增强。自研及未识别插件默认保留。启用 optional/bootstrap 需了解其全局增强范围；已启用的此类插件如果位于 plugins 目录则按正常规则处理。

## 生成与启动

输出必须是 Agent 安装目录下一个不存在的直接子目录，禁止覆盖 plugins、activations、config 等原目录。选择器复制 KEEP JAR，不删除原文件。先审核报告再生成，并用真实业务验证入口、出站、异步传播、数据库/MQ 等链路：

```bash
export SW_MOUNT_FOLDERS=plugins-lite,activations
java -javaagent:/opt/skywalking-agent/skywalking-agent.jar -jar app.jar
```

回滚只需恢复原挂载配置（官方默认 plugins,activations），重启 JVM。activations 原样保留。使用自定义 plugin.mount 的环境需将原有额外目录和运行时要求人工纳入部署，工具只分析标准 plugins、optional-plugins、bootstrap-plugins。每次重新生成使用新的目录名，不覆盖已有目录。

静态证据并非实际运行使用清单：动态加载、外置容器、外部 classpath、shade/relocation、自定义 ClassLoader 或未输入的部署依赖可能缺失。依赖树和最终包应覆盖全部实际运行依赖；不确定的组件用 --keep 保留。选择器不保证全量插件覆盖或启动加速，收益须对相同业务/JDK/资源配置实测。