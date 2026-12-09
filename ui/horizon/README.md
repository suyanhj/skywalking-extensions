# Horizon HTTP 慢请求扩展

首阶段实现，以 Horizon v1.1.0 固定提交为基线。前端通过原 BFF 的 native Trace API 和现有 traces:read 权限读取数据，不连接 ES/BanyanDB、不修改 OAP、Agent 或业务代码，不增加认证旁路。普通应用 Native Trace 下方菜单 `/layer/general/http-traces`（分组时保留分组路径）；复用 LayerShell 服务选择和缓存目录，旧 `/operate/http-traces` 重定向到普通应用。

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

默认 Docker 工作区在退出后清理，源码缓存不清理。显式 `HORIZON_WORKDIR` 要求新目录且保留（Docker 模式包含 source、extension、Dockerfile）。`--prepare-docker` 只准备构建上下文供 CI 使用。默认镜像标签包含 Horizon 版本及扩展提交号。CI 复用 GitHub Actions 源码/原生 pnpm store 和 BuildKit GHA layer cache（cache mount 本身不跨 runner 导出），仍执行现有测试及镜像 smoke。

## 本地开发（需要 Node.js/pnpm，仅用于源码热更新）

```bash
bash ui/horizon/build.sh --prepare-only
cd ui/horizon/target/horizon
pnpm install --frozen-lockfile
pnpm dev
```

Node 24+、pnpm 10.33.2，按上游文档配置 horizon.yaml 的 OAP 和认证。`--prepare-only` 默认准备 `target/horizon`，若已存在则拒绝覆盖，保留开发修改。镜像带官方提交及扩展提交标签。已有固定提交源码可以运行 `bash ui/horizon/install.sh /path/to/horizon`，重复安装仅在目标文件完全匹配时成功，发现修改停止。部署仍需验证实际 OAP、权限及旧 Trace 页面；镜像构建尚未在生产验证。回滚使用上一个镜像，不迁移 OAP 数据。

## 功能边界（首阶段）

OAP 10.4.0/11.1.0 的 native TraceQueryCondition 均没有针对 Entry+Http 的独立 Span 查询及排序字段，Horizon 原生列表按 Trace/Segment 分页。不能把先取 Top N 再过滤的结果称为全局排行。本页明确标为有限候选：默认最多 20 条近期 Trace，可显式选择 60/100 条与 OAP 候选获取顺序（开始时间或 Trace/Segment 耗时），最多 1/3/5 页、逐一调用原 BFF detail，客户端按所选服务、起始时间及 Entry+Http 筛选，按入口自身耗时排序；不发送会误过滤入口的 Segment 级耗时、状态或 Tag 条件。无匹配、详情失败、截断分别展示。选择入口后独立获取同一时间窗最多 20 条近期候选用于散点，若官方接口目录唯一匹配则按 endpointId 缩小候选范围，否则回退到服务级候选并标记，去除慢请求限制及 Trace ID，仍是有限候选，不是随机或全量样本。接口方法未知或冲突时不猜测。

已实现：入口身份（Trace/Segment/Span）、方法/路由/实例/状态/最小/最大耗时/单 Tag 同入口过滤、有限样本散点及切换、HTTP 入口匹配分页（每页 20 条，候选自动续读和余量缓存）、入口响应时间线/结束线、完整链路切换、连续同父同类调用折叠（异常子树不折叠）、原生瀑布与 Span 详情、保守同 Segment 区间并集；不同 Segment 时钟未确认时排除，明确未覆盖耗时不能解释为 CPU/GC 等。没有自动刷新或并发批量全库扫描。

新增：按需调用官方 MQE，展示服务/已确认接口 RPM、P50/P95/P99、错误率，已确认实例 JVM CPU、Heap、Young/Old GC 次数/耗时。图表使用原查询时间窗和分钟粒度，标出选中入口的响应区间；缺失值不补零。点击其他入口可切换指标目标，仅当当前授权服务目录唯一匹配时查询，未知接口或实例跳过。分享使用绝对窗口与 Trace/Segment/Span ID，重新通过授权目录及原 BFF 查询；只保存方法、状态、耗时等允许字段，不分享路径、实例名、Tag 或凭据，不能恢复这些敏感过滤条件。

未完成：精确全量排序分页、独立同路由全量散点、跨服务/跨层目录完整解析、实际 OAP 集成和权限回归。上述边界不以候选结果冒充验收通过。CI 验证固定源码安装与编译、入口、覆盖与折叠算法，生产联调另行进行。

### 查询能力核对

- [OAP 10.4.0 TraceQL 官方文档](https://github.com/apache/skywalking/blob/v10.4.0/docs/en/api/traceql-service.md)、[OAP 11.1.0 TraceQL 官方文档](https://github.com/apache/skywalking/blob/v11.1.0/docs/en/api/traceql-service.md) 均明确：原生 SkyWalking TraceQL 依赖 Query Traces V2，仅 BanyanDB 实现，ES/JDBC 不支持。11.1.0 的 `kind` 过滤也仅适用于 OTLP datasource，不能据此宣称原生 HTTP Entry 排行可用。
- 保持现有 OAP 唯一数据源，不引入直连 ES 或新增 Agent 数据。原生 TraceQueryCondition 没有 HTTP Entry 自身耗时的排序字段；多页候选和 endpointId 不是精确全量入口查询。生产全量排行仍是未解决能力，不以遍历整个时间窗给 OAP 增加无限压力。

### P1：请求对比与重复调用

在已加载候选中选择同接口另一入口进行对比。推荐基线只使用独立散点候选：当前点前后五分钟、同接口、实例范围内至少三条其他成功入口，取最接近候选中位耗时的样本。显示样本数，不将样本中位数当作 SLA。比较按已确认父子关系下的完整逻辑路径（不含实例 ID，包含服务/组件/操作/类型/目标及精确 db.statement），显示次数、累计耗时、错误、仅当前/仅基线和最慢成员。未知或重复身份、缺失引用、无效时间显式提示；没有警告不证明无漏采。重复调用覆盖为同 Segment 同实例响应区间并集；累计耗时包含并行和响应后调用。串行/重试只是同实际父节点下非重叠重复或失败后成功的线索，不自动推断 SQL 模板或业务原因。实例样本表仅用独立散点中同接口的已采集请求，显示样本数、中位数、最慢、错误及未知状态；不代表真实流量比例。上述分析复用已加载数据，不增加 OAP 请求。

实例 JVM 横向对照：按需获取原授权服务的实例目录（最多 24 小时活动回溯，非绝对时间目录），只能选择一个已确认且不同的同服务实例。固定查询两实例 CPU、Heap、Young/Old GC 耗时，最多八次顺序 MQE，使用原绝对时间窗，缺失或失败的实例不补零，不影响另一实例的可用曲线。切换目标或取消时中止后续查询；不自动轮询。

### P1/P2 增量

常用查询按账号/provider 区分浏览器 localStorage（非服务器私有存储），最多 20 项，保存相对时间、服务 ID、方法、状态、耗时、候选上限和排序；不保存路径、实例、Trace ID、Tag 或子调用条件，恢复前确认授权服务目录，手动执行查询。散点复用官方 brush 事件，只对独立同接口候选进行框选组/其余组对比，至少每组 3 条；展示实例、已观测下游服务、入口/内部错误及可判定分母，标注不确定链路。链路包含筛选在本地对确认归属的同一个子 Span 做 AND（组件、服务、耗时、异常），可筛入口成功且内部错误；命中列表可打开 Span 详情。以上三项不新增 OAP 查询。暂不支持任意标签分布、独立告警记录库叠加、全量精确排行和完整实机验收。

### P2：事件与标签分布

按需使用官方 events.query，限定当前授权服务和原始绝对时间窗，最多一页 100 条候选。为避免分组权限未经实机验证时扩大范围，目前要求全局 events:read；在本地严格核对 layer、服务、实例/接口及时间重叠，标记截断。展示 OAP 已报告事件名称、类型和起止时间与请求区间，不显示消息或参数，不推断缺失的发布/重启/GC/告警事件，也不读取独立告警记录库。框选对比新增 HTTP status code 标签分布（仅 http.status_code/http.response.status_code，合法三位 1xx–5xx，冲突或缺失不纳入可判定分母）；不读取任意标签值。

## Docker CI 与联调

独立 Horizon CI 在集成测试通过后构建带缓存优化的官方 Dockerfile，检查镜像的两个提交标签；使用 readonly 模式和不可达 OAP 启动真实容器，验证健康接口、HTTP 页面深链接与原 Trace 页面 SPA fallback、打包 JS 中扩展存在、未登录事件 API 拒绝。通过后上传 amd64 Docker tar.gz、inspect.json 及 SHA256SUMS（保留 7 天，不发布仓库镜像）。此项不是浏览器登录或真实 OAP 联调。

下载 CI artifact 解压外层 ZIP 后：

```bash
sha256sum -c SHA256SUMS
docker load -i horizon-http.tar.gz
docker run -d --name horizon-http -p 8081:8081 \\
  -e HORIZON_TEMPLATES_MODE=readonly \\
  -e HORIZON_OAP_QUERY_URL=http://YOUR_OAP:12800 \\
  -v /path/to/horizon.yaml:/app/horizon.yaml:ro \\
  skywalking-horizon-http:ci
```

实际配置文件需包含已配置的认证（不要复用无用户的 CI 配置）；挂载配置时以其中的有效配置为准，OAP 10.x 需 readonly。OAP 11.x 可按实际模板管理能力选 live。使用现有 OAP 验证授权账号菜单/刷新、受限账号拒绝、同入口过滤、事件/指标可用性及原 Trace 页面。保留旧镜像作为回滚。当前 CI 只针对 linux/amd64，不代表 arm64 或生产 OAP 已验收。

### UI 布局与按需加载

使用官方 LayerShell、共享服务选择/缓存目录、TraceListPanel 折叠侧栏与官方散点/Span 弹窗。筛选工具条和明细采用原 Trace 页的紧凑布局、主题变量及按钮尺寸。进入页面不查询 Trace；Run query 后才读取有限候选详情（入口识别必需）。选择请求仅展示已读取的响应时间线，不自动查询同接口样本。散点、调用分析、指标、实例、事件、完整链路分标签按需挂载；散点需要再次点击加载，指标和事件各自确认。分享链接只恢复条件，手动确认查询。高级条件、常用查询默认收起。现有算法与候选限制不变。真实浏览器视觉与 OAP 数据仍需复测。

### 实际分页与控件精简（覆盖前述旧候选上限/常用查询说明）

普通应用 GENERAL 的 Native Trace 下方使用官方服务选择，不再显示 Layer 或候选上限。只保留最新、最慢排序。每次 Run query 冻结时间窗、服务、条件；上一页/下一页直接发送对应 OAP pageNum（固定 pageSize=20），仅读取本页所需 Trace，V2 inline spans 不重复读取。V1 严格限制当前页 segmentId，避免把同 Trace 其他 Segment 入口重复列到各页。原生 TraceBrief 没有总数，Horizon 提供 hasNext；不显示虚假总条数或总页数。全局排序是 OAP Trace/Segment 顺序，页内按入口自身时间/耗时排列；入口和子调用条件在本页核验，空页仍可翻下一页。常用查询入口和浏览器存储实现移除；已有本地数据不自动删除。权限或服务不满足的分析标签隐藏；无可用基线显示原因，调用分析可直接加载对照样本。仍须进行真实浏览器和 OAP 验收。

### 统一官方 Trace 瀑布图

HTTP 详情仅保留一个 Trace 标签，直接使用官方 TraceWaterfallView（原 Trace 页默认瀑布图同一个组件），沿用其服务色条、状态、类型、组件图标、树缩进和耗时条。全链路默认可见，可在同一视图切换仅响应区间；响应结束线与超出响应结束标识保持。按组件折叠默认开启：仅同实际父节点、Segment、服务、实例、Span 类型、组件的连续叶子调用归组（不同操作/peer，至少两次连续同级调用才折叠）；不跨越其他兄弟，不改变原始顺序和缩进。非叶子调用及线程包装保留原始节点。线程分支折叠默认开启，可单独关闭，只对同一真实父节点下连续、同服务实例、明确同线程池名称且带数字后缀的 JdkThreading SwRunnableWrapper 归组；不同 Segment 保留为各自独立成员，展开恢复原始带编号节点和独立子树，绝不合并内部调用。展示树采用官方返回顺序和引用选择，歧义显式提示并禁止折叠；分析树仍使用严格引用。关闭按组件折叠恢复全部原始行并隐藏所有折叠箭头及线程折叠选项（仅响应区间仍可独立过滤）。异常/未知身份/不确定时间子树、入口、命中筛选及其祖先不折叠。组耗时显示成员实际时间区间并集，重叠去重；悬停显示完整覆盖、累计及最慢单次。背景条为实际区间并集，不虚构 Span。普通 Trace 页不传扩展参数，保持原行为。官方渲染器也纳入 UI overlay，不使上游 BFF/依赖缓存失效。

真实父节点支持原地展开/收起全部子树，保留原始节点名称、耗时、深度和位置，折叠时显示隐藏 Span 数、错误数及不确定标识。单次叶子原样显示。重复组展开直接替换成原始成员行，首行保留收起按钮，不再保留独立汇总行。手动折叠不会修改 Span 或其父引用。

MyBatis `DefaultSqlSession.select* / insert / update / delete` 是一个完整 SQL 展示单元：只在真实 SQL 调用根节点提供子树折叠；其内部 ShardingSphere、连接池、JDBC 等后代保持原始顺序、缩进与 Span 详情，不再进行组件汇总或嵌套折叠。正常 SQL 根节点默认收起；错误、不确定、命中及受保护路径默认展开，手动收起时仍显示隐藏 Span 数与错误数。其他分支的折叠规则不变。

HTTP Trace 顶部默认仅显示省略的 Trace ID（支持复制），标识详情按需展开完整 Trace/Segment/Span ID、实例和响应区间。所有扩展瀑布行统一固定宽度的折叠控制槽；展开组数量放在 Peer 地址后（无 Peer 时紧跟名称），箭头和计数不再改变同级名称位置。普通 Trace 页样式保持不变。响应后/跨响应结束仅标注晚结束分支的边界，非异常；完整视图中响应后时间条淡化，跨实例时钟未校准，不能据此判定阻塞或后台任务空闲。

折叠开关默认均开启，同一视图切换入口保留开关选择，清除手动展开/收起状态。仅在存在超出响应的 Span 时显示数量，悬停可看响应结束时间。

仅响应区间模式过滤完全不重叠的调用（保留必要祖先），跨响应 Span 保留完整耗时及结束线右侧背景条；存在可见跨响应调用时左侧 80% 为 HTTP 区间、右侧 20% 为延伸区间，分别线性缩放并提示右侧时间轴压缩；没有延伸时 HTTP 区间占满。完整 Trace KPI 不变。右侧占比为当前行或组在 HTTP 区间内的时间并集 / HTTP Entry 耗时，并非自身耗时、阻塞比例或关键路径，父子或并行行占比不能相加。正常响应后子树不重复标注，顶部数量仍统计实际记录的所有晚结束 Span。

HTTP 请求主页面复用官方 TraceDistribution，散点以当前 HTTP 页的入口耗时为准，点击打开详情、框选仅过滤当前页，不发起额外查询；原生 Trace 页及详情同接口独立对照散点保留。一次确认查询固定时间窗及筛选，顺序读取 OAP 候选页直到凑满 20 个匹配入口或候选耗尽，所有入口/子调用筛选在计数之前执行；多余匹配与已显示页缓存，向前翻页不重查，候选耗尽的空下一页不跳转。无全局 HTTP 排名/总数保证，按 OAP 候选顺序分配页面并在页内排序；支持取消，显示扫描进度及详情失败数，单批查询失败不会伪装成已耗尽。详情侧栏列表独立滚动，分页位于独立底栏。

HTTP 请求顶部沿用官方 Trace 双栏布局（筛选区约 4 份、分布图约 1 份，窄屏上下排列），右侧分布图采用紧凑高度和正常/错误图例，查询前保持空图位置，打开详情后布局不变；散点和筛选功能、数据分页保持原行为。

高级条件默认展开，仍可手动收起；桌面双栏散点图内部随筛选卡片高度伸缩，不再限制绘图区最大高度，窄屏独立保持紧凑高度。切换条件面板不重新查询或重建散点容器。

筛选输入建议：Endpoint/实例保留自由输入，首次聚焦才启用官方服务目录查询，Endpoint 输入按 300ms 防抖、每次最多 50 个目录候选；HTTP 方法前缀从路径建议剥离，按方法筛选已知 HTTP 名称。Tag 复用官方 TagInput，按需读取 Trace tag keys/values；仍只支持一个入口标签 key=value 的精确匹配，目录建议不保证属于当前 HTTP 入口。子组件、下游服务从当前页已加载 Span 和现有服务目录提供最多 100 个本地建议，Trace ID 仅手工输入。建议加载不触发 Trace 查询；仍需执行查询应用筛选。

可编辑筛选统一复用官方 TagInput，新增 plain 模式接受外部候选，不进行标签解析或标签接口查询；原 trace/log 模式保持原行为。移除 EditableFilter 和原生 datalist，沿用官方主题、Teleport 浮层和键盘交互，候选来源、查询防抖和缓存策略不变。

时间范围与官方 Trace 控件对齐：默认 30 分钟，保留 5 分钟并增加 3/6/12/24 小时，自定义复用 DateTimeField 与 recordTimeRange 校验（最多 7 天，超过 6 小时提醒）。查询与分享接受同一范围，确认时冻结绝对起止时间，翻页复用；未修改的分享时间保留毫秒精度。目录/Tag 建议仍限制近期最多 60 分钟，不等同历史范围；分钟粒度指标和实例对照仍限定原有 1 小时窗口并明确提示。

Trace ID 从空变为非空时自动选择官方「不限制时间范围」，允许随后手动选择预设/自定义时间，清空 ID 恢复原时间选择。无时间范围仍走服务作用域的原生 list（精确 ID，省略 startMs/endMs），V1 detail 同样不传时间并按 ID 缓存，HTTP Entry 及其他筛选保持原有语义；不发起无 ID 的无限时间查询。分享链接仍恢复明确时间窗；无时间查询的同接口对照、指标、事件与分享使用所选入口前后各 15 分钟的有限上下文，不使用当前时间。冷层及较老 OAP/BanyanDB 的查找范围受官方后端限制，未找到时可指定历史时间。

详情移除独立同接口分布 Tab，查询同接口快捷操作保留已确认窗口（不限时间时使用入口附近上下文），清除其他过滤并用最新排序；Method+Endpoint 精确查询尝试目录确认唯一 Endpoint ID 后缩小 OAP 候选，未确认回退服务候选。顶部散点仍是当前页，框选同接口样本可展开差异；调用分析新增同钟响应区间组件并集覆盖排行、紧凑重复调用及折叠基线；手动基线复用已缓存页，推荐仍仅独立成功样本；实例请求样本移至实例对比（Trace 权限可看缓存，JVM 指标仍需权限与有限时间窗）。各统计为观测样本，不表示全量、阻塞或因果。
