# ChatMe Agent Harness 总施工蓝图

> **定位**：把 ChatMe 从「直连模型聊天客户端」升级为「**端侧优先、融合对话、有隔离工作区与沙盒的个人工作 Harness**」。  
> **上位原则**：严格服从[产品纲领](product-charter.md)与[开发约定](../AGENTS.md)——用户说想办什么事，恰米在隔离环境里想办法办成并交付可打开的成品；需要拿主意或跨风险边界时再问用户。

本蓝图为跨 Session 施工主文档。以下已拍板决策直接生效，实施阶段不得擅自回退或擅自扩 scope。

---

## 一、已拍板的核心决策（冻结口径）

| 维度 | 最终决策 |
|---|---|
| **沙盒底座** | 端侧沙盒为主（Android `isolatedProcess` + **QuickJS-Android**），抽象统一 `SandboxRunner` 接口预留远端容器 |
| **首批工作能力** | ① 文件加工与成品交付 ② 受控联网查证（用户自配检索 API + 直抓网页）③ 手机系统协同（分享接收 / SAF / 日程）④ 外部 Remote HTTP MCP（放能力阶段末尾） |
| **授权策略** | **按风险分级授权**（沙盒内只读/计算/写临时文件自动跑；外网读、外发私人材料、外部写与副作用逐级确认）+ **污点外泄升级防护** |
| **产品形态** | **融合对话，无感升级**：明确干活直接办；拿不准时先答复并在末尾问一次「要帮你做吗」；**用户拒绝后本会话不再主动询问**，除非用户主动提出 |
| **并发模型** | **允许跨会话并发**（同会话严格串行，全局并发设上限如 3），后台跑长任务时不阻塞去别的会话聊天 |
| **分支与工作区** | **按分支/检查点快照隔离**（内容寻址 Blob + 轻量 Manifest），编辑重问、重生、切叶互不污染且重复大文件去重 |
| **上下文工程** | 作为与执行层同等的核心子系统（Phase 0.5 / Phase 1 同步落地）：大内容卸载、稳定前缀吃缓存、渐进披露、可逆压缩账本 |
| **备份边界** | 工作区大文件与产物**不进**现有 20 MiB v2 备份；跨设备恢复后历史成品卡片遇缺文件优雅降级提示 |

---

## 二、既有架构红线与显式修订

对照[架构](architecture.md)、[写点清单](core-write-sites.md)与 [PackageBoundaryTest.kt](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt)：

### 永远不变的红线
1. `:app → :core`，`:core` 纯 JVM，零 Android / Room / 网络依赖。
2. `AppDb` 严格由**主进程单库写入**，所有库写走 `Admission` 代次与 `SessionWrites` 串行；网络、工具执行、用户确认、等待任务退出均在会话锁外。
3. `secure/Keys` 凭据**绝不进入**工作区文件、沙盒进程、工具参数/结果、日志、MCP 透传或备份。
4. 关闭所有工作能力或开启安全模式后，基础聊天、设置、阅读、分支历史与恢复仍完整可用；`SKILL.md` 仍不能自行提权或执行脚本。
5. 绝不自动重放已提交的外部副作用（进程强杀重启只标记 `PAUSED`，由用户确认续跑）。

### 需要同步文档与边界测试的 4 项显式修订
1. **单进程 → 主进程单库 + 无权限副进程**：允许 `AndroidManifest.xml` 声明 `android:isolatedProcess="true"` 的沙盒服务，仅执行计算并通过白名单 Binder IPC 读写当前任务工作区。
2. **工具默认关 / 3 轮 / 逐次批准 → 任务级分级授权 + 预算控制**：放开 `MAX_ROUNDS = 3` 与 1024/8192 字符串硬限，改由 `RiskTier`、`WorkBudget` 与熔断规则控制。
3. **`ReplyRun` 归属发起 VM + 全局单 `active` → `ChatMeApp` 级 `WorkEngine` + 按会话并发**：运行生命周期脱钩 UI，切页面/旋转/退后台不中断；删除会话先封锁该会话并取消等待该会话运行。
4. **新增包边界**：激活并扩展 `PackageBoundaryTest.kt` 中的 `runtime`、`sandbox`、`capabilities` 规则（不反依赖 UI/Compose/Keys，跨层全部通过 `:core` 契约与显式端口）。

---

## 三、目标分层与源码落点

基线：`app/build.gradle.kts` 当前 `minSdk 26 / targetSdk 35`，Room `AppDb` 当前 `version = 13`。

```text
core/src/main/kotlin/app/chatme/core/
  ├── HarnessContracts.kt     RiskTier, WorkRunState, StepEffectState, WorkOfferPolicy, WorkBudget
  ├── ContextContracts.kt     ContextLedger(任务账本), OffloadRef, DisclosureSpec
  ├── WorkspaceContracts.kt   WorkspacePath(强校验), SnapshotManifest, ArtifactMeta, DiffSummary
  └── SandboxContracts.kt     ExecutionSpec, ResourceLimits, ExecutionResult

app/src/main/kotlin/app/chatme/
  ├── runtime/                【大脑与调度：纯规则+编排，不依赖 Compose/Keys】
  │   ├── WorkEngine.kt         应用级任务引擎（跨会话并发、检查点、重试、防死循环、成本护栏）
  │   ├── ContextEngine.kt      上下文组装、工作区卸载、稳定前缀排序、渐进披露、可逆压缩
  │   ├── WorkIntentRouter.kt   无感升级判定、末尾提议、“拒绝不再问”状态转换
  │   ├── PolicyGuard.kt        分级授权、Taint(读过隐私即升级外网确认)、安全模式检查
  │   └── WorkService.kt        Android ForegroundService（targetSdk 35 合规声明、通知进度与停止）
  ├── sandbox/                【手脚隔离层：工作区存储 + 沙盒执行器】
  │   ├── WorkspaceStore.kt     内容寻址 blobs/ + 分支 Manifest + 配额 + 引用计数 GC
  │   ├── SandboxRunner.kt      统一接口（端侧实现 + 远端骨架）
  │   ├── LocalSandboxService.kt  isolatedProcess + QuickJS-Android + 白名单文件 IPC + 强杀超时
  │   └── ArtifactVerifier.kt   确定性成品校验（CSV/XLSX/ICS/HTML/数值核对）
  ├── capabilities/           【四大工作能力：全部注册进统一工具体系，可单独启停】
  │   ├── files/                长附件索引检索、工作区读写、文档/表格/清单/HTML-PDF 成品生成
  │   ├── web/                  用户自配检索 API（Tavily/Brave/SearXNG）+ 安全网页抽取落盘
  │   ├── system/               分享 Intent 接管、SAF 目录持久授权与差异预览、ICS/日历交接
  │   └── mcp/                  轻量 Remote MCP Client（仅 Streamable HTTP/SSE，凭据走 Keys）
  ├── net/                    【三协议升级】
  │   ├── Tools.kt              ToolDefinition(含 riskTier/idempotent), ToolOutput(摘要+产物引用)
  │   ├── ToolProtocol.kt       OpenAI/Anthropic/Gemini 并行调用、大参数、Prompt Cache 标记、错误分级
  │   └── ModelCapabilities.kt  模型工具/缓存/并行能力记录与探测
  ├── data/                   【Room v14+ 与准入升级】
  │   ├── Admission.kt          按会话并发运行表(activeBySession) + 全局并发上限 + 恢复全排斥
  │   ├── WorkEntities.kt       work_runs / work_steps / work_artifacts / workspace_snapshots / mcp_servers
  │   ├── WorkDao.kt            原子步骤检查点、分支快照绑定、成品查询
  │   └── Recovery.kt           重启将未终结 work_runs 标 PAUSED（绝不重放）、清理孤儿工作区 Blob
  └── ui/                     【融合对话前端】
      ├── WorkCards.kt          对话流内紧凑进度条、成品卡片、折叠“查看过程”抽屉
      ├── ApprovalSheet.kt      大白话风险确认卡（对象+内容+影响）与 ask_user 结构化追问卡
      ├── WorkOfferChip.kt      末尾轻量提议芯片（[帮我做] / [不用，只聊聊]）
      └── ArtifactPreview.kt    内置隔离 WebView(HTML/图表)与原生表格/清单勾选预览 + 系统导出分享
```

---

## 四、六大核心子系统关键设计规格

### 1. 协议、模型能力与错误自愈
* **模型能力门禁**：`ModelEntity` 新增 `toolSupport`（`YES / NO / UNKNOWN`）与 `cacheSupport` 字段。`NO` 的模型走纯聊天路径，**不触发工作提议**；`UNKNOWN` 首次遇协议报不支持工具时自动降级并记住状态。
* **三协议并行与续传**：`ToolStream` 支持 OpenAI / Anthropic / Gemini 单轮多 `tool_calls`，正确保留 Gemini `thoughtSignature` 与推理模型 `reasoning_content`；放开参数分片上限（如 128 KiB），超长写文件鼓励模型分段或落工作区。
* **错误喂回而非崩溃**：参数校验失败、脚本异常、文件不存在等错误，**封装为结构化错误 `tool_result` 喂回模型自愈**；仅对连续同类失败（默认 3 次）或不可恢复网络/鉴权错熔断。
* **瞬时容错**：区分可重试错误（网络抖动、429、502/503/504 → 指数退避重试，保留前面已落盘步骤）与硬错误（401、余额不足、配置失效 → 立即停止并提示）。

### 2. 上下文工程（`ContextEngine`）
彻底替换当前 `ChatLogic` 的“条数硬截断 + 字节粗估报错”：
1. **大内容强制卸载**：附件全文、网页正文、>2 KiB 工具输出一律落工作区文件；模型上下文中只保留 `OffloadRef(path, bytes, preview, lineCount)`，按需用检索/切片工具读。
2. **稳定前缀（Prompt Cache 友好）**：
   * 固定前缀：核心系统规则 → 基础工具声明 →（如有）常驻技能规范；按服务商协议打缓存标记（如 Anthropic `cache_control`）。
   * 动态尾部：工作区当前目录摘要、当前 `ContextLedger` 状态、本轮用户消息。绝不把每步都在变的时间戳或文件树插到 system prompt 头部破坏缓存。
3. **渐进式披露**：默认仅向模型暴露核心文件/追问工具与可用能力目录（名称 + 一句话描述）；模型决定调用某类能力（如表格生成、联网查证、某条 `SKILL.md` 或某个 MCP）时再动态挂载其详细 schema/说明。
4. **可逆压缩（Compaction）**：当请求估算占用达 `contextWindow` 的 70% 时，把早期已完成的多步工具往返压缩为结构化 `ContextLedger`（目标、已核实事实、已生成成品路径与校验状态、待办与卡点）；**优先使用路由中配置的轻量模型执行压缩**，无配置则用当前模型；原始步骤永存 `work_steps` 与工作区不丢失。
5. **分支清洁**：任务结束后，后续普通对话默认只继承“最终回答 + 成品引用清单”，不把中间十几轮试错日志拖进每一轮后续闲聊。

### 3. 隔离工作区与分支快照（`WorkspaceStore`）
* **存储位置**：`noBackupFilesDir/workspaces/`（天然不进 Android Auto Backup，与 `AppDb`、`secure/`、`picked/` 完全隔离）。
* **内容寻址 + 分支快照**：
  * 文件实体按 SHA-256 存入 `blobs/<hash>`（只读不可变，重复附件/副本零冗余）。
  * 每条分支节点 / 任务检查点仅保存一份极小的 JSON `SnapshotManifest`（虚拟路径 → blob hash + size + mime + taint 标记），存入 `workspace_snapshots`。
  * **分支语义**：在消息 M 处“编辑重问”或“重新生成”时，新分支从 M 的父节点快照分叉，**完全不受兄弟分支修改污染**；切换叶子自动切到对应快照视图。
* **路径与配额**：虚拟路径严格校验（禁止 `..`、绝对路径、控制字符、符号链接）；单会话配额默认 200 MB / 500 文件；删会话或删分支子树后，按全库 `workspace_snapshots` + 活跃运行引用计数安全清理孤儿 blob。

### 4. 风险分级、污点防护与融合交互
* **三级风险模型（`PolicyGuard`）**：
  * `INTERNAL_SAFE`：读已附加材料、工作区读写/搜索、QuickJS 无网计算、生成成品、校验成品 → **自动执行**。
  * `EXTERNAL_READ`：联网查公开信息、读已授权 SAF 目录、只读 MCP → **首次/跨域确认，可授予本任务范围**。
  * `EXTERNAL_EFFECT`：向外部发送含本地私人材料的内容、写入/覆盖 SAF 目录、拉起外部/日历提交、有副作用 MCP、远端沙盒上传文件、超预算续跑 → **每次必确认**（大白话展示：对象、内容、影响）。
* **Taint 外泄防线**：外部文本（网页/PDF/MCP 返回）进入上下文包裹不可信数据标签；一旦任务读取过用户私人附件/工作区文件，工作区会话即标为 `tainted`，此后任何外网请求（含 `web_search` query、`web_fetch` URL）自动升级为 `EXTERNAL_EFFECT` 强制展示完整外发参数供用户放行。
* **融合对话与“拒绝不再问”**：
  * `ConversationEntity.workOfferPolicy`：`AUTO`（默认）/ `DECLINED` / `ACTIVE`。
  * 明确委托直接进工作流；纯问答直接普通回复；边界模糊时正常回答末尾附 `WorkOfferChip`（`[帮我做]` / `[不用，只聊聊]`）。
  * 用户点击拒绝或在下一句口头拒绝 → 持久化为 `DECLINED`，**后续回复彻底隐藏提议芯片与追问**，直到用户显式委托干活再切回 `ACTIVE`。
* **人机协作**：提供内置 `ask_user` 工具（挂起为 `WAITING_INPUT`，弹选项/简短输入卡，答完原地续跑）；任务运行中用户发新消息支持排队注入下一轮思考（中途纠偏），不强杀重来。

### 5. 端侧 QuickJS 沙盒（`LocalSandboxService`）
* **内核级隔离**：`AndroidManifest.xml` 注册 `android:isolatedProcess="true"` 服务进程。该进程无存储权、无网络权、无法访问 `AppDb` 与 `Keys`。
* **受控 IPC 桥接**：仅暴露最小 AIDL/Binder 文件操作口（`list / readBytes / writeBytes`），由主进程校验 `runId + 虚拟路径 + 配额` 后代理读写当前任务工作区快照。
* **资源熔断**：单次执行硬限时间（默认 15s，可配上限 60s）、堆内存上限（如 64 MB）、输出字节上限；超时或异常由主进程直接 `killProcess` 回收，零残留。
* **内置实用能力**：打包轻量纯 JS 辅助库（CSV/XLSX 读写、日期计算、统计、Markdown/HTML 组装），让模型写 20 行 JS 就能稳定产出可打开的真表格和真报表。

### 6. 并发、后台保活与防死循环（`WorkEngine` + `Admission`）
* **跨会话并发**：`Admission` 将单 `active: MutableStateFlow<ReplyRun?>` 升级为 `activeRuns: StateFlow<Map<String, ActiveRun>>`（key 为 `sessionId`，全局并发上限 3）。同一会话同时只能有 1 个运行；`restore()` 仍要求所有活跃运行为空。
* **每步落盘 + 前台服务**：每完成 1 步（模型返回或工具完成）立即在锁内原子更新 `work_steps` 与 `work_runs` 检查点；进入多步工作超过 3 秒自动升起 `WorkService` 前台通知（按 `targetSdk 35` 规范声明 `FOREGROUND_SERVICE_DATA_SYNC` 或短时任务类型，带当前步骤与“停止”按钮）。
* **防死循环与费用护栏**：检测连续 3 次相似调用或连续报错即熔断；累计记录每步真实 `promptTokens / completionTokens / cachedTokens`，默认单任务步数上限（如 15 步）与 token 预算软上限，触达后挂起 `PAUSED` 展示当前进度和已消耗 token，由用户决定是否加步续跑。

---

## 五、分阶段施工计划（每阶段独立可合入、可验收）

### Phase 0：核心契约、协议升级与模型能力底座
* **做什么**：
  1. `:core` 新增 `HarnessContracts.kt`、`ContextContracts.kt`、`WorkspaceContracts.kt`、`SandboxContracts.kt`。
  2. 升级 `net/Tools.kt`、`net/ToolProtocol.kt`：三协议并行工具调用、大参数支持、`ToolOutput` 摘要与引用、错误分类（可重试 vs 致命）、Prompt Cache 标记。
  3. `Entities.kt` 扩展 `ModelEntity`（`toolSupport`、`cacheSupport`），补齐探测与手工覆盖规则。
  4. 更新 `PackageBoundaryTest.kt` 纳入 `runtime` / `sandbox` / `capabilities` 分层边界。
* **验收门禁**：
  * OpenAI / Anthropic / Gemini 模拟 SSE 测试覆盖：单轮并行工具、错误喂回自愈、缓存标记、429 退避、不支持工具模型拒绝进工作流。
  * `:core:test`、`ApiTest`、`UnitConverterTest`、`PackageBoundaryTest` 全绿。

### Phase 1：隔离工作区、Room v14、跨会话并发与上下文引擎
* **做什么**：
  1. `AppDb` 升级至 `version = 14`（`MIGRATION_13_14` + 导出 schema）：新增 `work_runs`、`work_steps`、`work_artifacts`、`workspace_snapshots` 表；`conversations` 新增 `workOfferPolicy`。同步更新 [写入点清单](core-write-sites.md)。
  2. 实现 `sandbox/WorkspaceStore.kt`（内容寻址 Blob + 分支快照 + 路径校验 + 配额 + GC）并接入分支切换、编辑重问、重新生成与删会话清理链路。
  3. 改造 `data/Admission.kt` 支持跨会话并发（同会话串行、全局上限 3、恢复全排斥）。
  4. 实现 `runtime/ContextEngine.kt`（工作区卸载、稳定前缀、渐进披露、可逆压缩账本）与 `runtime/WorkEngine.kt`（每步落盘、`WorkService` 前台保活、防死循环、费用护栏、`ask_user`、中途纠偏、强杀恢复标 `PAUSED`）。
* **验收门禁**：
  * 真机/插桩验证：会话 A 跑多步任务时切会话 B 聊天不串写；编辑重问/切分支工作区隔离不污染；模拟进程强杀重启后精准从上一步 `PAUSED` 恢复且不重放副作用；删会话零孤儿 Blob；`MigrationTest`、`BackupRecoveryTest`、`Phase5BranchIntegrationTest` 全绿。

### Phase 2：端侧 QuickJS 隔离沙盒与安全防线
* **做什么**：
  1. 引入 QuickJS-Android 依赖（确认 ARM64 release ABI 与 R8 规则），实现 `sandbox/LocalSandboxService.kt`（`isolatedProcess="true"` + 白名单 Binder 文件 IPC + 硬超时强杀 + 内存限额）。
  2. 实现 `sandbox/SandboxRunner.kt` 端侧实现与远端骨架。
  3. 实现 `runtime/PolicyGuard.kt`（三级风险判定 + Taint 污点外泄拦截 + 外部文本不可信边界封装）。
  4. 实现 `sandbox/ArtifactVerifier.kt`（确定性格式校验与数值回读验证）。
* **验收门禁**：
  * 对抗测试全通：路径逃逸（`../`、绝对路径、符号链接）、死循环超时强杀、OOM 分配爆炸、沙盒内尝试联网/读 `AppDb`/读 `Keys` 全部失败；间接提示词注入诱导把本地隐私拼进外网请求被 Taint 机制拦下。
  * Release R8 构建 + `lintRelease` 通过，验证 APK 体积增幅与真机运行正常。

### Phase 3：四大工作能力与成品交付闭环
按优先级依次接入（每项均独立可开关，安全模式停用外部能力）：
1. **P3-A 文件加工与成品交付（最高优）**：长附件分段索引/搜索工具（复用 `DocumentParser` + OCR）；工作区读写；基于 QuickJS/本地库产出 **Markdown / HTML / PDF（WebView 打印导出）/ CSV / XLSX / 结构化清单 / `.ics`**，强制经 `ArtifactVerifier` 校验。
2. **P3-B 手机系统协同**：`MainActivity` 接入 `ACTION_SEND` / `ACTION_SEND_MULTIPLE` 分享直入；SAF 目录持久授权（只读 `EXTERNAL_READ`、写入 `EXTERNAL_EFFECT` + 差异预览）；日历 `.ics` / `ACTION_INSERT` 交接。
3. **P3-C 受控联网查证**：用户自配检索 API（Tavily / Brave / SearXNG，密钥走 `Keys`）+ 复用 `net/` 安全策略的网页正文抓取落盘（禁自动重定向、公网 HTTPS、限字节、受 Taint 监管）。
4. **P3-D 外部 Remote MCP（本阶段末尾）**：仅支持 Streamable HTTP / SSE 远端服务；工具动态发现默认全部 `EXTERNAL_EFFECT`；凭据走 `Keys`、不进备份、安全模式暂停、每轮复核配置有效。
* **验收门禁**：4 条端到端真实链路在模拟服务 + 真机全通，且关闭全部能力后原聊天零回归。

### Phase 4：融合对话 UI、无感升级与内置轻预览
* **做什么**：
  1. 实现 `runtime/WorkIntentRouter.kt` 与 `ui/WorkOfferChip.kt`（明确干活直接办、模糊末尾问一次、拒绝持久落盘不再问）。
  2. 对话流组件 `ui/WorkCards.kt`：紧凑进度状态条、成品交付卡片、折叠“查看过程（N 步）”抽屉、预算/恢复操作条。
  3. 确认与协作 `ui/ApprovalSheet.kt`：大白话风险确认卡（对象/内容/影响/Taint 警告）、`ask_user` 结构化追问卡、运行中纠偏输入。
  4. `ui/ArtifactPreview.kt`：隔离 WebView 预览 HTML/图表（禁任意外网/本地文件访问）、原生清单勾选与表格预览、一键导出/系统分享；兼容旧备份缺失成品的优雅降级展示。
  5. 技能中心渐进融入：按任务推荐匹配 `SKILL.md`（仅作指导注入，保持只读不提权）。
* **验收门禁**：
  * 对照[产品纲领第六节](product-charter.md#六如何判断一次改动值得做)：普通用户无需配工具、无需学入口即可完成核心任务；拒绝提议后连续多轮零打扰；深浅色、旋转、字号放大与现有主题兼容。

### Phase 5：Harness 评测与回放基线（贯穿 P1–P4，P5 收口固化）
* **做什么**：建立固定真实任务回归集（初期 12 条基准：多截图清单、多 PDF 汇总对比、账单出 XLSX、网页多源查证、HTML 轻应用生成、间接注入外泄拦截、弱模型工具报错自愈、长任务触发压缩不失忆、编辑重问分支工作区隔离、切会话并发、强杀恢复不重放、拒绝提议不再问）。
* **交付**：每次修改系统提示、上下文压缩策略或工具定义，必跑 Mock 回归基准，并按需抽样跑真模型对照完成率、必要确认次数、token 消耗与零越权/零虚报指标。

---

## 六、新 Session 开工纪律

新开 Session 实施任意阶段时，按以下 4 步执行：
1. 先跑 `git status -sb`、`git log -1 --oneline`、`git worktree list`，并读取本文件与对应阶段涉及的现有源码。
2. **只做当前一个 Phase**（大 Phase 如 P3 按 A/B/C/D 拆小 PR/提交），不跨阶段偷跑预建抽象。
3. 每新增或修改 Room 表、文件写点、包依赖，必须同步更新 [docs/core-write-sites.md](core-write-sites.md)、[docs/architecture.md](architecture.md) 与 [PackageBoundaryTest.kt](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt)。
4. 按[验证矩阵](development-guide.md#验证矩阵)实跑对应 JVM + 插桩测试（禁用 `UP-TO-DATE` 冒充实跑），并报告命令、实跑结果、未测项与剩余风险。
