# Horizon 入站与出站请求分析扩展

以 Horizon v1.1.0 固定提交为基线。前端通过原 BFF 的 native Trace API 和现有 traces:read 权限读取数据，不连接 ES/BanyanDB、不修改 OAP、Agent 或业务代码，不增加认证旁路。普通应用 Native Trace 下方菜单 `/layer/general/http-traces`（分组时保留分组路径）；复用 LayerShell 服务选择和缓存目录，旧 `/operate/http-traces` 重定向到普通应用。

## Docker 构建（推荐，无宿主机 Node.js/npm/pnpm）

宿主机只需 Linux 常用系统命令、Git、Bash、Docker + Buildx（BuildKit）；首次构建需要访问 GitHub、基础镜像仓库和 npm registry。

```bash
bash ui/horizon/build.sh
# 或明确指定 Docker 构建模式
bash ui/horizon/build.sh --docker
# 自定义镜像标签
HORIZON_IMAGE=skywalking-horizon-http:dev bash ui/horizon/build.sh --docker
```

官方源码缓存于 `ui/horizon/target/cache/upstream/<HORIZON_COMMIT>`。固定提交不变且缓存完整时，不访问 GitHub；每次仅从本地缓存快速复制临时工作区，不覆盖开发目录。修改版本时下载新提交并保留旧缓存。缓存损坏或被编辑时提示，仅删除对应提交缓存即可重新下载。

Docker 使用固定上游的多阶段 Dockerfile 加小型版本补丁，分为两个独立构建上下文：干净上游（完整官方 package 产物）与 UI 扩展（版本接入文件及扩展目录）。首次完整构建后，修改扩展仅重新构建 SPA，复用 BFF、workspace、MCP、生产依赖等原有产物；无变更时所有构建层可命中缓存。BuildKit 按目标平台保存 pnpm store，版本升级时仍可复用已有依赖。第一次冷构建需构建原版 UI 和扩展 UI，耗时不会凭空消失。不要使用 `--no-cache` 或在每次构建前执行 docker builder prune。缓存命中取决于本机 builder 是否保留缓存及基础镜像是否变化。

默认 Docker 工作区在退出后清理，源码缓存不清理。显式 `HORIZON_WORKDIR` 要求新目录且保留（Docker 模式包含 source、extension、Dockerfile）。`--prepare-docker` 只准备构建上下文供 CI 使用。默认镜像标签包含 Horizon 版本及扩展提交号。本地 Docker 构建只编译生产代码及打包，不执行 Vitest，也不将前端 `*.test.*` / `*.spec.*` 纳入镜像构建阶段的类型检查：上游测试在一次性 build stage 中移除，扩展测试不进入 Docker overlay；源码缓存及 `--prepare-only` 工作区保留完整测试。生产 Vue/TypeScript 类型检查及 Vite 构建保持开启。CI 在独立的 integration job 执行完整现有测试及编译检查，通过后才构建镜像并执行 smoke。CI 复用 GitHub Actions 源码/原生 pnpm store 和 BuildKit GHA layer cache（cache mount 本身不跨 runner 导出）。

## 本地开发（需要 Node.js/pnpm，仅用于源码热更新）

```bash
bash ui/horizon/build.sh --prepare-only
cd ui/horizon/target/horizon
pnpm install --frozen-lockfile
pnpm dev
```

Node 24+、pnpm 10.33.2，按上游文档配置 horizon.yaml 的 OAP 和认证。`--prepare-only` 默认准备 `target/horizon`，若已存在则拒绝覆盖，保留开发修改。镜像带官方提交及扩展提交标签。已有固定提交源码可以运行 `bash ui/horizon/install.sh /path/to/horizon`，重复安装仅在目标文件完全匹配时成功，发现修改停止。部署前需按实际 OAP、权限及原生页面完成环境验收。回滚使用上一个镜像，不迁移 OAP 数据。

## 使用与功能

在普通应用中选择服务，打开 Trace 下方的「入站请求分析」页面（Entry + HTTP）。进入页面不会自动扫描 Trace，执行查询后才加载数据。

| 模块 | 当前能力 |
| --- | --- |
| 查询 | HTTP Entry 自身耗时；方法、精确路径、实例、状态、耗时、单个入口 Tag；子调用组件、下游服务、最小耗时、错误 |
| 时间 | 默认最近 30 分钟；5/15/30 分钟、1/3/6/12/24 小时及自定义（最多 7 天，超过 6 小时提示）；输入 Trace ID 自动切换不限时间，清空恢复原时间 |
| 分页 | 每页 20 个匹配入口，自动续读候选，余量和已读页缓存；最新/最慢排序，取消查询 |
| 散点 | 当前页入口开始时间和 HTTP 耗时，点击详情，框选过滤；同接口框选样本对比 |
| Trace | 官方瀑布图、组件和线程分支折叠、SQL 子树折叠、仅响应区间、响应结束线、标识详情和 Span 弹窗 |
| 调用分析 | 组件覆盖排行，按名称/调用路径汇总，线程归并、多列排序、展开原始 Span，快慢请求基线比较 |
| 指标 | 服务/接口/实例、JVM、线程池、数据库连接池、虚拟数据库/缓存/MQ、下游服务 |
| 实例对比 | 同接口样本统计、同服务两实例 JVM 指标对照 |
| 事件 | 已上报的 OAP Event 关联，按需加载 |
| 分享 | 固定时间窗与 Trace/Segment/Span ID；恢复后手动执行，接收者按自身权限读取 |

### 查询及分页口径

- 从 OAP Native Trace API 获取候选（V1 Segment / V2 Trace），以当前服务的 Entry + Http Span 为准；入口方法、路由、状态、标签及耗时必须属于同一入口。链路包含条件要求同一个已确认的子孙 Span 同时满足全部子条件。
- 「子调用错误」匹配已关联的 isError=true 子孙；「入口成功且内部错误」还要求 Entry.isError=false。包括响应后异步错误，未知状态不是成功。命中子调用在瀑布图高亮。
- 首次确认查询冻结时间窗及条件。顺序读取候选，直至凑满一页或候选耗尽；仅缓存匹配入口所需的 Trace，上一页复用缓存。V1 按候选 Segment 限定入口，避免跨页重复；V2 inline Span 无需再取详情。候选失败和耗尽分开提示，不伪造总数。
- **排序不是全时间范围精确 HTTP Entry 排名。** OAP 原生接口没有这一排序字段；使用 OAP 候选顺序分配页，再按入口时间/耗时进行页内排序。不提供无限并发扫描或伪造全局排行。
- 输入框候选采用官方目录和 TagInput；Endpoint 防抖 300ms，目录每次最多 50 个；实例和 Tag 近期回看最多 60 分钟。子组件/下游候选复用当前页及服务目录（最多 100 个建议）。允许自由输入，不依赖建议完整性。
- 指定 Method + Endpoint 且目录确认唯一 ID 时缩小 OAP 候选，否则回退服务范围。Trace ID 精确查询可省略起止时间，不能无 ID 执行无限时间查询；冷数据可能仍需指定时间。
- 「查询同接口」保留已确认时间窗（不限时查询采用入口附近有限窗口），清除其他筛选并按最新排序。散点只展示当前页，不额外读取全量历史；框选分析是观测样本而非真实流量分布。

### Trace 与调用分析

默认保留完整链路，按组件和线程分支折叠默认开启。连续同父、同服务/实例/Segment 等符合条件的调用才分组；MyBatis SQL 根节点作为独立展示单元，内部调用不二次折叠。错误、命中及不确定路径保留原始关系，展开恢复原始成员、顺序与层级。关闭组件折叠恢复原始行。

仅响应区间保留与 HTTP 时间相交的 Span 及必要祖先；跨响应结束的 Span 保留完整耗时和右侧时间条。可见延伸区间使用独立压缩比例（80%/20%），不会把后续后台执行算成 HTTP 耗时。响应后标记并非错误。

调用统计默认按服务+名称、仅响应区间、归并数字后缀 JdkThreading Local wrapper；支持按精确调用路径及仅重复调用。统计不含 HTTP 入口本身。累计、均值、最大取完整 Span 耗时；覆盖是同 Segment、同实例的响应区间并集，重叠去重。不同组件或父子占比不可直接相加；未覆盖不能解释为 CPU、锁或 GC，覆盖也不是阻塞/关键路径。

基线对比优先使用已缓存同接口请求，也可手动加载独立样本（最多一批 20 个候选）；推荐仅来自入口前后 5 分钟内、同接口/实例范围至少 3 个其他成功候选的中位数附近样本。按确认的完整路径/操作/目标/精确 SQL 语句对齐，差异仅作排查线索。跨时钟、缺失引用、未知状态显式提示。

### 指标、实例及事件

指标及 JVM 实例对照固定在所选 HTTP Entry 开始前后各 10 分钟，MINUTE 粒度。切换分类、对象按需加载，复用当前指标页缓存；不因为主查询范围很大或后台 Span 很长而扩大窗口。使用官方 TimeChart，合并同单位可比较序列；标线为请求所在分钟，空值不补零。

| 分类 | 指标 |
| --- | --- |
| 服务/接口/实例 | 请求量、延迟（平均或分位数）、错误率 |
| JVM | CPU、Heap/Non-heap 及上限、线程数量/状态、Young/Old GC 次数及耗时 |
| 线程池 | meter_thread_pool：工作线程、配置、队列、累计任务 |
| 数据库连接池 | meter_datasource：按 name/status 分组 |
| 虚拟数据库 | database_access_*：请求量、延迟、成功率 |
| 虚拟缓存 | cache_access_* / cache_read_* / cache_write_*：总/读/写量、延迟、成功率 |
| 虚拟 MQ | mq_service_*：生产/消费量、成功率及传输延迟 |
| 下游服务 | service_*：实际关联服务访问量、延迟、成功率 |

虚拟依赖从当前入口关联 Span 的 Layer/Peer 精确匹配官方目录（normal=false）；真实下游从关联 Entry 确认。未确认实体不猜测。实例目录需确认且仅允许 24 小时近期回看；缺少 Meter 或 OAP 未启用规则时提示。池级/服务级指标是聚合观察值，不表示某个请求必然使用该池或导致指标异常。慢 SQL、缓存慢命令、MQ Topic 级及独立中间件运行指标仍使用官方页面。

实例样本统计不代表全量；JVM 对照仅选一个同服务、已确认且不同的实例，最多八次 MQE。事件要求全局 events:read 及已确认服务，按原查询时间窗和精确服务读取最多 100 个候选，返回后严格匹配 Layer/实例/接口及时间。兼容 OAP 10.4 ES 的数字 layer 字段，省略有冲突的 OAP layer 过滤参数；错误信息折叠。未上报的事件/GC/告警不自动推断。

分享及不限时间查询的同接口样本/事件采用明确的有限上下文（不限时时围绕入口前后各 15 分钟）；不分享路径、实例名、Tag 或凭据。

### 性能、生命周期与权限

- 仅使用原 BFF、Trace API、MQE 和 Event API，不直连 ES/BanyanDB，不新增采集或授权旁路。虚拟层指标必须有对应读取权限。
- 组件统计、折叠、框选及已加载样本对比在前端计算。图表使用官方 ResizeObserver 和 dispose 生命周期。
- 查询取消、服务/Layer 切换、关闭详情或卸载时终止对应浏览器请求，并用版本标记拒绝迟到结果；停止继续扫描候选。指标/事件及实例目录查询同样支持取消。不保证 OAP 已经开始执行的存储查询同步停止。
- 已确认分页缓存随重新查询、服务/Layer 变化或页面销毁释放。未设候选硬上限，也未承诺任意大结果集内存上限；长窗口低命中可能扫描很多候选。

## 源码结构与维护

| 位置 | 用途 |
| --- | --- |
| frontend/http-traces/inbound/ | 入站页面、入口调用分析、事件及样本/实例对比 |
| frontend/http-traces/outbound/ | 出站页面、Exit 筛选及目标汇总 |
| frontend/http-traces/shared/ | Span 识别、查询分页、树与统计、指标、分享参数及共享样式 |
| frontend/http-traces/shared/components/ | 共享 SpanTimeline、SpanMetrics、MetricSeries 组件 |
| frontend/http-traces/navigation.ts | 两个请求分析页面的菜单接入 |
| patches/v1.1.0.patch | 路由、菜单、官方瀑布/统计/标签/图表及可选 API 取消信号 |
| versions.env | 固定官方版本、提交及全部 UI overlay 目标 |
| build.sh / install.sh | 缓存构建、版本检查、幂等安装 |
| patches/v1.1.0.docker.patch / smoke-image.sh | Docker 增量构建及镜像验证 |

入站与出站模块仅依赖 shared 及公共导航，不互相引用；shared 不依赖具体页面。测试随所属模块存放，CI 递归运行整个扩展目录；路由、安装目标及构建命令保持不变。共享组件增强均为可选参数，原生调用方式不变。升级官方版本时调整固定提交和补丁，校验每个 overlay 目标与接口；不维护完整 Horizon Fork。历史需求及验收场景见 [需求评审](../../docs/horizon-http-traces.md)，其早期方案不作为当前功能说明。

## Docker CI 与联调

独立 Horizon CI 在集成测试通过后构建带缓存优化的官方 Dockerfile，检查镜像的两个提交标签；使用 readonly 模式和不可达 OAP 启动真实容器，验证健康接口、HTTP 页面深链接与原 Trace 页面 SPA fallback、打包 JS 中扩展存在、未登录事件 API 拒绝。通过后，main 或正式版本标签在 amd64、arm64 原生 runner 分别构建与 smoke 验证，直接将已验证镜像发布到 GHCR，PR 只验证 amd64，不推送镜像。不再导出 Docker tar.gz 压缩包。此项不是浏览器登录或真实 OAP 联调。

正式版本发布且 Package 已设为 Public 后：

```bash
docker pull ghcr.io/suyanhj/skywalking-horizon-ui:1.1.0-0.1.0
docker run -d --name horizon-http -p 8081:8081 \\
  -e HORIZON_TEMPLATES_MODE=readonly \\
  -e HORIZON_OAP_QUERY_URL=http://YOUR_OAP:12800 \\
  -v /path/to/horizon.yaml:/app/horizon.yaml:ro \\
  ghcr.io/suyanhj/skywalking-horizon-ui:1.1.0-0.1.0
```

实际配置文件需包含已配置的认证（不要复用无用户的 CI 配置）；挂载配置时以其中的有效配置为准，OAP 10.x 需 readonly。OAP 11.x 可按实际模板管理能力选 live。使用现有 OAP 验证授权账号菜单/刷新、受限账号拒绝、同入口过滤、事件/指标可用性及原 Trace 页面。保留旧镜像作为回滚。主线和正式发布的 Docker smoke 同时验证 linux/amd64、linux/arm64；不代表生产 OAP 已验收。

## 验收与当前限制

CI 覆盖入口/子调用筛选、查询分页、时间范围与 Trace ID、分享、瀑布树及折叠、调用覆盖/统计、指标分组及依赖权限、事件和取消请求；同时运行选定官方 API/Trace/路由测试、完整编译及 Docker smoke。CI 不连接真实 OAP。

功能基线已由用户在实际环境确认视觉及主要交互符合预期；新一轮代码收尾仍需 CI，并按部署环境验证权限、历史实例、虚拟实体和事件、极长 Trace 与大时间窗性能。保留上一个可用镜像，回滚只需恢复镜像并重启 UI，不迁移 OAP 数据。

精确全量 HTTP Entry 排行/分页仍是查询层待研究能力。OAP 10.4.0/11.1.0 Native TraceQueryCondition 无独立入口排序字段；原生 TraceQL V2 依赖 BanyanDB，不能把它视为 ES/JDBC 的入口精确查询方案。参见 [10.4.0](https://github.com/apache/skywalking/blob/v10.4.0/docs/en/api/traceql-service.md) / [11.1.0](https://github.com/apache/skywalking/blob/v11.1.0/docs/en/api/traceql-service.md) 官方文档。

## 出站请求分析（HTTP / RPC）

普通应用 Trace 下新增独立出站页面，仅匹配当前服务已采集的 Exit + HTTP / RPCFramework，不将 DB/Cache/MQ 作为独立查询对象；完整 Trace 仍保留这些调用。共享候选分页、缓存、取消、时间线、散点和 Span 详情。目标 Peer/域名、操作包含、HTTP Method/状态码、组件、实例、状态、耗时、Tag、Trace ID 及下游 Entry 关联可组合；HTTP 特有条件只匹配 HTTP。列表不展示 URL 查询参数或片段。无 Entry 的后台任务只要 OAP 候选返回即可纳入。

目标汇总仅计算已扫描并缓存的匹配样本，可按目标/操作细分；P95 为样本最近秩，错误状态未知独立计数。来源按可确认父引用回溯本服务最近 Entry，未确认不推断第三方；指标复用入站组件，默认分类为调用方服务/实例，另有 JVM、线程池，直接使用已授权 Exit 的服务与实例标识，不依赖 Entry、Endpoint、目标 Peer 或近期实例目录；历史实例由 OAP 返回实际数据，缺失不补零。客户端关系及已关联的真实下游服务为独立按需分类，需确认目标与权限；目标匹配失败不影响自身指标。全部指标使用 Exit 开始前后各 10 分钟，服务关系是聚合指标而非 URL 级指标。没有全局 Exit 排名保证；排除高频 DB/Cache/MQ 可减少列表结果，但底层仍扫描候选 Trace，低命中可能扫描更多。暂不新增 OAP/Agent/存储接口。
