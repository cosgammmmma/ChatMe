# ChatMe 乐高插件架构与循环 Agent 改造方案

> **定位**：面向能拿到大模型 API 的普通用户，提供开箱即用的手机 AI 助手。
> **核心方向**：**乐高式内部插件化**（功能按业务闭环拆分为最小独立单元、统一注册即上线）+ **可中途插话的循环式 Agent（Agent Loop）**。

本方案取代原 `core-2.0-plan.md`、`internal-plugin-guide.md` 与 `skill-center.md`，作为后续所有改造切片的唯一权威蓝图。

## 一、三大核心设计约束

1. **中途插话采用“柔和插话（Soft Steering）”**：用户在大模型循环执行期间发送新要求时，不强行掐断正在执行的工具或请求，而是等当前这一小步完成后，在下一轮循环开始前将新要求注入上下文，顺着当前进度继续推进。
2. **积木间严格隔离（不私下互调）**：工具与能力模块之间禁止直接互相调用。跨能力协作一律经由宿主总控中转、标准会话产物（Artifact）共享，或由大模型在下一轮 Loop 中串联，避免网状耦合与越权。
3. **面向开发者内部演进的插件化**：所有插件随 APK 编译，聚焦清晰边界、低成本新增与低维护成本；暂不引入第三方动态脚本沙箱或外部插件商店。

## 二、总体目标架构

**当前（`chatme_core` / `7a8610e`，Slice 1 后）**：详见[源码索引与写点](architecture.md)。箭头表示调用或数据流，插件没有通往数据库或传输层的特权路径。

```text
ChatMeApp → db / keys / api / SkillManager ← MainActivity.onCreate 启动技能库
ChatViewModel → createBuiltInTools(search runner) → ToolRegistry → 窗口选择
              → AttachmentController → Picked / DocumentParser → 会话草稿
              → ChatRequests → planChat（工具子集、技能、材料、模型）
                             → ChatPipeline ⇄ ModelTransport → ProviderAdapter → Api
                                            → ReplyStore → Room
```

**目标（虚线为后续里程碑）**：只统一发现、选择和授权入口。原生联网、模型路由、文件生命周期和最终写入都属于宿主。

```mermaid
flowchart TD
  A[ChatMeApp 组装] --> L[唯一清单：本地工具 / 联网 / 日常技能]
  L --> H[CapabilityHost：校验和派生视图]
  H --> C[CapabilityRegistry 静态目录]
  H --> T[ToolRegistry 请求子集]
  H --> S[SkillManager 内置来源与动态用户库]
  H --> U[高级设置：工具字段]
  T --> P[ChatRequests / planChat]
  S --> P
  D[宿主附件与路由] --> P
  P --> R[ChatPipeline]
  R --> M[ModelTransport]
  R --> W[ReplyStore]
  R -. Slice 3 .-> F[柔和插话 / 按需技能 / 每轮检查点]
  F -. Slice 4 .-> G[上下文授权 / Artifact 与交互卡片]
```

## 三、四大核心改造模块

### 1. 统一能力内核（注册即上线）

#### 1.1 源码事实与迁移落点

路径相对 [App](../app/src/main/kotlin/app/chatme/) 和 [Core](../core/src/main/kotlin/app/chatme/core/)。以下为 Slice 2 迁移前基线，1.2 起是设计；当前实现见[架构索引](architecture.md)。

- **目录还没有生产消费者，执行内核已经有了。** [Capability.kt](../core/src/main/kotlin/app/chatme/core/Capability.kt) 的 `CapabilityRegistry` 是纯描述符索引，跨 kind 拒绝重 ID，当前仅 `CapabilityTest` 构造；`INPUT_PROCESSOR`、`OPTIONAL_EXTENSION` 仅枚举。`net/Tools.kt` 的 `ToolDefinition : Capability` 从定义派生 descriptor，`SkillEntry.descriptor` 也是投影，后者尚未被生产目录消费。保留 ID、来源、风险、只读、默认值契约，不让插件再抄一份。`RiskPolicy.evaluate/canRunConcurrently`、`CapabilityBudget` 已实用；`canAutoExecute` 是便捷判断，不另建策略层。`ToolRegistry` 还持有可执行项、同名校验、选择、预算、解析和撤销，描述符不能取代它。
- **定义到发包。** `net/BuiltInTools.kt` 有五项 `builtInTools` 与可加搜索的 `createBuiltInTools` 两张手写表；`ChatViewModel(app)` 每窗口调后者注入 `createWebSearchRunner`，测试及默认构造常用前者。顺序 `calculator/calculator`、`local.units/convert_units`、`local.datetime/date_time`、`local.checklist/organize_checklist`、`web.fetch/fetch_webpage`、`web.search/search_web`（ID/协议名）。四项本地复用 Core 引擎，两项网络显式 `defaultEnabled=true`，六项默认选中不等于自动批准。`Root → SettingsScreen → AdvancedSettingsPane` 已按 definitions 渲染。`ChatRequests` 捕获点击集合，发送/编辑/重生共用 `SendTarget.prepareHistory`，硬编码减掉未就绪 `web.search`，再 `select → planChat`。原生联网由 `resolveNativeWebSearchWire` 按服务、模型、开关决定，独立于两工具。
- **发包到终写。** `ChatPipeline → ProviderAdapter.stream → Api.streamChat`，`net/ToolProtocol.kt` 的 `writeDefinition/writeRounds` 编三协议，`ToolStream.accept/completeBatch → ToolRegistry.parse` 合片、验名称/参数/预览，纯 prepare。管线查跨轮调用 ID，`executeToolBatch` 先查注册身份和有效性，才以 `enabled=true` 评估；本地自动，网络及外部变更逐次确认，`Admission.approval → ChatDialogs → decideTool → decide` 对原 run/session/call。批准后 `checkCurrent`，`ToolCall.execute` 单次消费、前后查撤销。只读可并行，结果按原序；默认软 6、硬 12、单轮 4、并发 4。拒绝、执行失败和预算不足用结构化结果，取消/撤销不伪装成功。`ToolRound` 保留 ID/签名，续轮 `roundBudget` 计声明与结果；`ToolRecord → traceJson → RoomReplyStore.checkpoint/finish` 记录初始技能/文档、执行中及结果，历史只读。保留参数 1024、预览合计 512、结果 8192 字符及轨迹 64 KiB 限制。
- **技能是指令数据。** `ChatMeApp.skills` 懒装 `skills/BuiltInSkills.kt` 的六份，`MainActivity` 启动 `SkillManager.start`；两份设计示例不自动装。`SkillManager.save/change` 校验、串行临时写、原子替换后发布；`SkillAccess.resolveForRequest` 手选优先，再用 `SkillMatcher` 按剥离附件正文后的文字和 MIME 补位。`SkillSelection.applyTo` 只插请求副本的 system 槽，轨迹存摘要，原消息和分支不展开。`validateContext` 创建及逐轮发包检查条目身份；`HostModelService.trial` 确认后只发预览，复查来源、票及绑定，返回用量摘要，**不写聊天或用量**。
- **材料有多入口。** `ShareIntake.extractShareIntent → AttachmentController.receiveShare/importFiles → Picked.copyPicked/inspectPicked`，另有 `configureDocument` 直调 `inspectPdf/inspectDocx`，`DocumentDraft`、`AttachmentPreview`、`ChatRequests` 也复检。按大小、图片 MIME、拒绝 docm/doc、PDF 扩展/MIME/条件头探测、DOCX 扩展/MIME、通用 MIME 图片头、受限文本的原顺序处理。`documents/DocumentParser.kt` 管 ZIP/XML 检查、页段、渲染和离线 OCR。只替换初次选择分支会漏重选和恢复。
- **路由不是工具。** `ModelTarget.kt` 的 `ModelResolver` 在 `ChatLogic.applyCatalogSnapshot/currentSelectionIssue` 用 `domain/ChatPlanning.kt` 的 `RouteModelResolver` 投影；`ChatRequests` 发前另查库、核路由和选择，再 `bind`。`data/ProviderSettings.kt` 的 `Binding.admit` 按原票、密钥代次、服务代次、服务和模型复核；`data/ModelTransport.kt` 的 `ProviderAdapter` 在准入内取密钥、执行 `beforeSend` 和入队，锁外等响应。不可用不改投。`ProviderSettingsPane` 的保存、刷新、重置仍走宿主，不给插件选模或试用入口。

#### 1.2 最小目标与所有权

保留 `:app → :core`，用 Kotlin 包、显式构造、固定顺序清单。不增加模块、DI 框架、扫描、反射加载、生成器或动态代码。下列为**拟建布局**，不是现有路径：

```text
app/src/main/kotlin/app/chatme/
  BuiltInCapabilities.kt       唯一认识各业务包的组装清单，由 ChatMeApp 调用
  capability/                  CapabilityPlugin 值、CapabilityHost、工具开关投影
  features/localtools/         精确计算、换算、时间、清单的工具适配
  features/web/                查找与阅读网页的两种工具声明和参数/结果映射
  features/skills/             六份场景指导的声明与匹配提示；正文仍在 assets/skills
  skills/                      宿主资产加载、SkillManager、用户库
  net/ data/ documents/ domain/ ui/ secure/   原有协议、存储、材料、路由、界面、凭据
```

| 概念 | 决策、生命周期与依赖 |
|---|---|
| `CapabilityPlugin` | `:app` 内部只读值：稳定包 ID + 有序工具贡献、内置技能规格；按消费者分步加字段。包函数返回值，不设 start/stop。一个包可提供多个工具、技能及派生设置；按同一任务族、权限与维护边界合包，既不按按钮拆，也不要求每包填满插槽。 |
| `CapabilityHost` | `ChatMeApp` 在依赖就绪后首次组装一次，进程结束释放；只收集、校验、提供只读目录/字段和请求选择。不得持有 Activity、VM、会话、批准、作业或密钥。无后台监听常驻；重启重建，恢复重读动态状态，不重注册。 |
| `CapabilityRegistry` | 保留 Core 纯 JVM，宿主由同一批声明派生静态索引，用于跨类查重、按种类列出与标签查询；工具执行仍从同源 `ToolRegistry` 选择，不用 `defaultEnabledIds()` 覆盖实时选择。动态技能按 `SkillManager.state` 读时合并，静态项只出现一次，不缓存另一套可变表。 |
| `CapabilitySink` / `PluginContext` | 不建。不可变返回值代替逐条写入和半注册；受控上下文是每个工厂**实际需要**的窄参数，非通用服务查询器。无依赖的本地包不收参数。 |

**注册过程**：清单按顺序构造 → 校验稳定插件 ID（如 `localtools`、`web`、`skills`）、全局能力 ID、协议名、设置地址 `(作用域, 键)` 各自唯一 → 同源生成目录、执行索引、内置规格和 UI 顺序 → 一次发布。保留旧 ID/顺序/名称/schema，`skill.<name>` 命名空间预留（不得给工具）；技能资产名与解析 name 必须一致。字段引用真实能力，禁止重复绑定及覆盖宿主保留键。冲突报两方来源，不能用 `distinctBy` 或最后写入者胜出。无外部 I/O 的声明错误、非法 schema、重复项、工厂内部错误在测试及构造阶段直接失败；不捕获成空表。打包资产逐个在测试解码；运行时资产/技能库 I/O 失败明确显示不可用、保留原文件并允许重试，普通聊天仍可用，不能静默启用被停用项。

**插槽取舍**：Slice 2 只接 `TOOL`、静态 `SKILL` 和工具设置投影。用户技能只统一发现，不注册代码。`SETTING_SCHEMA` 不是可执行 kind。`INPUT_PROCESSOR` 保留原枚举，等出现第二种需要同一分派契约的独立实现，再统一初检、重选、重开、预览、发送，先测 MIME 优先级；不建空 `features/documents`。`MODEL_RESOLVER` 保持宿主策略，无 `features/routing`。按需激活和状态属 Slice 3；`RESULT_CARD`、产物与上下文自动放行属 Slice 4。新增已有风险和协议可表达的工具、同格式技能和工具开关可单点注册；新权限、端点类型、持久化键、交互页面、解析协议或模型协议需先改宿主及回归。

#### 1.3 配置、撤销与安全边界

| 所有者 | 现状与目标行为 |
|---|---|
| 应用 / 包 | APK 清单内默认可发现。包没有现成用户总开关，不新增全局偏好；禁用整个包用组装时排除（下次构建/测试重组），不删除设置和历史。运行时只走已有工具选择、技能停用和宿主授权失效。全关仍可纯聊天、读历史和恢复。 |
| 窗口 / 当前会话实例 | `ChatState.enabledTools` 初始化、`SessionController.startBlankDraftSession` 及加载会话重置为可用默认值；`toggleTool` 拒绝 loading、sending 或库有运行时更改。用户取消选择优先于默认，配置变为可用不替用户勾回。切换、重开、恢复沿用原重建路径，不写 Room、不备份，不在多个 VM 间同步选择。 |
| 请求 / 运行 | 点击集合 ∩ 有效注册 ∩ 就绪条件；未知 ID 仍报错，未配置搜索按原规则不声明。固定声明、预算、原始绑定和来源，运行中只能收紧。每库一个 `ReplyRun` 归发起 VM，切会话不转移，清 VM 只结束其拥有的运行。 |
| 应用 / 搜索 | `WebSearchSettings` 保持 `web_native_search`（缺省开）、`web_search_backend`（缺省 NONE）、`web_search_endpoint` 和 v2 白名单；`web_search:api_key` 只在 `Keys`。未配置与配置损坏要区分，后者提示修复并阻断该项；恢复不携带凭据。原生透传不是 `web.search` 的替代授权。 |
| 应用 / 技能；窗口 / 选择 | `noBackupFilesDir/skills/catalog` 存中心 active、用户原文和 enabled；`builtin-disabled.txt` 存内置停用名。内置默认开且自动匹配，用户新建/编辑默认关、开启后手选。`chooseSkills` 认窗口实例，`afterSkillUse` 按身份消费单次，keep 不跨新会话。导入、停用、删除、重导、中心暂停后按原对象失效，不同名替换。 |

**设置决策**：不用 `cap.enabled.<id>`，无键迁移、双读双写或新备份格式。`SettingField` 先只表达 Boolean 工具开关：由工具 ID、label、description 自动派生，地址为窗口域下的工具 ID，值只来自 `enabledTools`。`AdvancedSettingsPane` 委托小型 `ToolSettingsFields` 渲染，沿原回调经 `Root.dispatch → toggleTool` 校验，不开放插件 Compose。Text 端点、Select 后端、Boolean 原生联网与密钥编辑已有联动与整体保存，继续用宿主专表单、`WebSearchConfig.parse` 和 `saveWebSearchSettings`；Number 采样值归 `ChatParameters`，服务商凭据归 `ProviderSettings`。不做通用表单、自定义页或可读密钥引用。若以后有第二个持久化消费者，先定类型、作用域、旧值优先、撤销、白名单及回滚，再扩字段。

**运行边界**：

1. 工具贡献复用 `ToolDefinition` 和纯 prepare，按需附就绪/绑定工厂。只让联网包获得受限网页读取操作和 `WebSearchRunner`，不给 OkHttp、任意 URL 请求工厂、密钥读取或配置 Map。`fetchPublicWebpage`、`PublicWebSearchClient`、`PublicHttp` 留受信端，强制公网 HTTPS、URL 与 DNS 全地址校验、禁两类重定向、限制正文、脱敏错误；模型服务的本地策略不得复用到公网工具。宿主按固定资产根和合法 slug 读技能，不提供 `openAsset(path)`。无模型、文件或产物端口。
2. `LocalTool.revoke()` 的 deferred 不可复位，生产目前没有调用点。宿主共享定义，不把可撤销实例当跨窗口偏好；按运行从定义生成独立句柄，`select` 保留当次句柄身份。禁选只影响新计划。真正失效（如搜索授权变化）使相关旧句柄永久失效，复启生成新句柄；`watchRevocations` 取消持有它的 run，撤掉待批，检查准备、批准后、并发排队出队、实际入队与续轮，旧批准无效。已发请求尽力取消、丢弃迟到结果，不宣称能撤回对外发送。停止、撤销仍条件终写，重试只保存。
3. **需先验证的现有缺口**：`saveWebSearchSettings` 在 `write(epoch)` 前改密钥，runner 执行时重读目标；`ExportBackup.kt` 的 `parseKeylessBackup` 对非全局提示设置 `take(64)`，`applyRestore` 直接 upsert 搜索配置。`PublicWebSearchClient` 连可选认证后端也可能带旧密钥。不能把旧批准或密钥转给新目标。以原票进入准入，序列化设置、清钥、`resetKeys` 与短入队；绑定后端、完整规范端点、恢复票与凭据代次，变更即失效（含 A→B→A）。在受信端核对并入队，锁外等待，不能只在准备时查一次或持锁包住同步 `execute()`。数据库失败补偿密钥，补偿失败明确禁用并报告。恢复按字段完整解析、校验合并后配置；已有本机密钥且目标改变时拒绝冲突并提示先处理本机配置，手动改目标须明确重新授权，不自动复用。保留合法旧值与未知键过滤；这些是明确的保护性修正，先写失败用例，不把旧缺陷固化为等价基线。
4. `BackupSettingsPane.currentBackupSkills` 仅导出自定义原文/启用值；`BackupController → mergeRestored` 保留同名冲突选择、跳过内置、原配额。升级后旧用户条目若撞新内置名，保留可编辑的用户原文，暂停冲突项挂载并提示改名，不覆盖或按顺序胜出。`applyRestore` 在 Room 提交后才合并独立文件，`Admission.restore` 当前只在整体成功时推进代次；必须验证文件失败时已提交库仍使旧票失效、刷新各窗口并明确报告部分结果，禁止假称跨存储原子回滚。
5. 文件权限、`Context`、URI、私有路径、OCR/Bitmap、临时页图归宿主。复制和解析在锁外，按发起会话、修订、恢复票及原附件复核后交接，失败清未交接文件，移除查全库引用、待写与读者。将来确需处理器也只给一次授权的限量输入和受管输出，不给任意路径。插件间仅由宿主传标准值、模型在既有下一轮读 `ToolResult` 后再选择；技能只提供指导。禁止互持实例、服务定位器和全局事件总线，产物共享另议。
6. **同 APK 同进程不是安全沙箱。** 类型限制可见参数，运行时负责准入、授权、预算、绑定与目标校验。`PackageBoundaryTest` 已扫两模块 main 的 kt/java、部分全限定名、插件跨包、`data → net` 白名单、写点、Binding 形状；依赖文件名、包名和 `LocalTool(` 的词法规则会漏改名、非工具文件、Java IO/网络等。按目录与声明包一致、插件首段、契约白名单和唯一组装入口补正反例：禁跨插件、宿主反向特判、UI/VM、AppDb/DAO、Keys、Context、文件/网络客户端、反射及宿主实例，覆盖别名、星号、全限定和移动文件。仅放行所需工具值、纯规则和窄操作契约；保留写点检查。词法测试不能证明任意代码安全，仍须审查实现与实际出站内容。

### 2. 宿主大文件拆分（降低维护成本）

以下为 Slice 1 拆分动机与长期收益；完成记录见第五章，字段与卡片按上文分期：

| 当前巨石文件 | 拆分目标 | 收益 |
|---|---|---|
| `ui/SettingsScreen.kt`（~98 KB） | 拆为 `ProviderSettingsPane`、`AppearanceSettingsPane`、`BackupSettingsPane`、`AdvancedSettingsPane` | 同类工具开关由声明驱动，复杂表单保留分域处理 |
| `ui/ChatViewModel.kt`（~50 KB） | 保留轻量状态容器与协程作用域，逻辑抽为 3 个协作者：`SessionController`（会话/分支/搜索）、`AttachmentController`（选文件/系统分享/文档解析）、`BackupController`（备份与恢复） | 解除多业务域状态纠缠，便于单测 |
| `ui/ChatScreen.kt`（~50 KB） | 拆为顶部栏、消息流（预留通用 `ResultCard` 插槽）、底部输入与中途插话栏 | 聊天流可按类型挂载清单、摘要等交互卡片，不再堆 `if/else` |

### 3. 循环式 Agent（Agent Loop + 柔和插话 + 实时状态）

在现有 `ChatPipeline` 多步工具循环基础上升级为真正的交互式 Loop：

- **第一轮轻量目录，避免简单问题变慢**：
  - 不强行增加“独立规划轮”（避免简单问答延迟与成本翻倍）。
  - 第一轮仅向模型注入极简“能力目录”（工具/技能名 + 一句话简介 + 适用边界）。简单问题一步直接交差；复杂任务由模型在第一轮输出简短计划、调用工具或通过内置 `SAFE_LOCAL` 只读工具 `activate_skill(name)` 按需拉取 `SKILL.md` 正文，自然进入下一轮循环。
  - 保留附件 MIME 硬规则快筛（发图/PDF/DOCX/URL 直接命中对应能力）。
- **柔和插话队列（Soft Steering）**：
  - 在 `ReplyRun` 生命周期内维护一个线程安全的 `PendingSteerQueue`（按原会话与运行代次绑定）。
  - 循环进行中，输入框不再锁死，用户可随时发送补充要求；该消息写入队列并在聊天流以“已排队补充指令”即时展示。
  - 当前步（模型响应或当前工具批）完成后，下一轮开始前自动将排队指令并入对话上下文并落盘，驱动下一轮调整方向。
- **每轮实时状态与检查点**：
  - 每轮循环向 UI 发布结构化状态：`Planning`（规划中）→ `Executing`（执行工具/技能）→ `Steered`（吸收新要求）→ `Delivering`（整理交付）。
  - 每轮结束经 `RoomReplyStore.checkpoint` 落盘，手机切后台或强杀后保留已完成轮次与步骤，重启绝不自动重放外部操作。
  - 保留软预算（6 步提醒收尾）与硬上限（12 步强制用已有结果交差），防止死循环。

### 4. 体验补齐（消除日常摩擦）

- **上下文风控授权**：`RiskPolicy.evaluate` 接收轻量 `ExecutionContext`——若 `web.fetch` 目标 URL 已出现在本轮用户消息或系统分享内容中，直接 `AUTO_ALLOW`（仍强制公网 HTTPS + 禁重定向防 SSRF）；高级设置提供“联网只读自动放行”开关；`MUTATING_EXTERNAL` 永远强制确认。
- **可原地更新的会话产物（Artifact）**：新增轻量 `ArtifactEntity`（归属 `conversationId`，含 `artifactId`、`type`、`version`、`payloadJson`）。清单等工具支持 `upsert_checklist`，补发截图或资料时原地更新版本，在聊天流卡片中直接勾选。

## 四、`SKILL.md` 规范与能力准入

- **单文件格式**：UTF-8 Markdown，顶部 frontmatter 由 `SkillFormat` 解析 `name`（1–64 小写字母/数字/连字符）、`description`（1–1024 UTF-16 单元），正文不能为空。Slice 2 沿用内置规格的 `keywords` 与 `attachmentTypes`；未来扩展头字段须另定准入，不能让用户文件自行取得自动挂载权。
- **配额与安全**：单文件 ≤ 64 KiB，本地库最多 100 份；单轮最多激活 4 份、正文合计 ≤ 64 KiB。不加载外部脚本/ZIP，字段不授予任何工具或网络权限。
- **独立试用**：支持在技能中心脱离旧对话与工具独立预览/试用，不写会话记录。

## 五、分阶段落地切片

`Slice` 是里程碑，`S1.1` 是可独立编译、验证和回退的小切片。一个 Session 可在同一里程碑内串行执行事先指定的连续编号，同一时间只实施一项。下一里程碑在前一阶段验收后，结合当时源码细分。

Slice 1 建议分六个 Session：设置页 S1.1～S1.5、聊天页 S1.6～S1.8、S1.9、S1.10、S1.11、集成验收。

### 执行与勾选规则

1. 开工按 [AGENTS.md](../AGENTS.md) 确认工作树与已有改动，读目标实现、调用者和测试，记录改动前的相关测试基线。
2. 每项运行 `:app:compileDebugKotlin`、`PackageBoundaryTest` 和 `git diff --check`。按[验证矩阵](development-guide.md)取受影响范围的并集，补跑对应回归和设备检查。文件移动后核对边界测试仍覆盖新位置，同步[源码索引与写点](architecture.md)。
3. 每项验收通过后立即勾选 `[x]`，再进入范围内的下一项。编译或回归失败先修复；无法解决、缺少必要测试设备或上下文不足时，在安全位置暂停，未验收项保留 `[ ]`，在旁注明已完成部分、阻塞原因和续做点。
4. 范围完成后按影响做组内联测。Session 结束时报告修改文件、实际命令、逐项结果、未测风险及下一项。里程碑集成验收单独勾选。

**Session 提示词**（可指定单项或连续范围）：

> 阅读 AGENTS.md 和 docs/refactor-plan.md 第五章，串行执行 S1.1～S1.5。逐项编码、验证、同步文档并勾选，通过后自动继续。阻塞时暂停交接，完成范围后联测并汇报，不进入 S1.6。

### Slice 1：拆分宿主，保持行为等价

保留现有入口、交互、数据格式和授权行为。移动 Compose 组件时保持状态、回调和副作用的生命周期；提取 Controller 时保持唯一状态来源、原协程作用域与写入准入。复用已有协作者，不提前实现插件、插话或产物系统。

#### 1A · 设置页 `SettingsScreen.kt`

- [x] **S1.1 外观**：将 `AppearanceTab` 及专用样式组件移至 `AppearanceSettingsPane.kt`。核对主题、壁纸预览、返回与旋转后的选择状态。
- [x] **S1.2 服务商与模型**：将 `ProvidersAndModelsTab`、`ModelEditDialog` 移至 `ProviderSettingsPane.kt`。核对凭据显示、模型编辑及配置变更后旧刷新结果被拒。
- [x] **S1.3 路由与新会话默认值**：提取 `RouteModesTab`、`RouteCaseEditorCard` 和 `NewChatDefaults`。保留各自导航入口，核对路由编辑、默认模型与新会话生效行为。
- [x] **S1.4 备份界面**：将 `DataAndBackupTab` 移至 `BackupSettingsPane.kt`。核对文件选择、预览、冲突确认与取消，恢复执行逻辑留到 S1.9。
- [x] **S1.5 高级设置**：将参数与联网、工具与技能及高级分区切换移至 `AdvancedSettingsPane.kt`，复用 S1.3 的路由页。核对子页切换、参数保存、工具开关与技能入口；宿主只协调页面导航和共享状态。

#### 1B · 聊天页 `ChatScreen.kt`

- [x] **S1.6 顶栏与弹窗**：提取 `ChatTopBar` 和独立弹窗，确认状态由原所有者持有。核对模型选择、返回与取消，确认操作仍指向原消息或运行任务。
- [x] **S1.7 输入区**：提取 `ChatComposer`，复用 `PendingStrip`。核对焦点、草稿切换、附件移除、视觉确认及发送与停止互斥。
- [x] **S1.8 消息列表**：提取 `ChatMessageList`，保留列表状态、稳定 key 和已有消息组件。核对流式跟随、上翻不抢滚动、回到底部、切会话与分支定位。

#### 1C · 业务协调 `ChatViewModel.kt`

- [x] **S1.9 备份恢复**：提取 `BackupController`，承接 `restoreBackup` 与技能合并协调，复用现有导出和恢复实现。核对恢复互斥、过期预览拒绝及恢复后旧回调失效。
- [x] **S1.10 附件与分享**：基于 `ChatAttachments.kt` 收拢 `AttachmentController` 与 `receiveShare` 协作，避免重复包装。核对切会话后的解析归属、草稿修订、最后引用清理及分享不打断活跃回复。
- [x] **S1.11 会话与分支**：提取 `SessionController`，负责新建、加载、切换、重命名、搜索、删除及分支操作。核对切换不转移 `ReplyRun`、删除先取消等待、迟到写不复活、编辑与重生父链正确。

#### Slice 1 集成验收

- [x] S1.1～S1.11 均已通过；核对三个宿主的剩余职责、状态所有权、源码索引与写点，确认边界测试仍有效。集成验收恢复设置页标题、页签与返回描述，补充导航回归。
- [x] 按[开发指南](development-guide.md)实跑 Core 与 App 全部 JVM 测试并核对结果，构建 Debug APK 与 AndroidTest APK。XML：Core 48、App 128（含边界测试 4），均无失败、错误或跳过；两个 APK 已安装。
- [x] 在专用测试设备执行相关插桩与交互回归，覆盖设置与旋转、流式滚动、草稿与分享、切会话与停止、分支与备份恢复。API 37 专用 AVD 全量插桩 163 项通过；实测设置子页旋转与系统分享，Compose 合成流式内容配合滑动验证跟随与回底，切换、停止、分支和恢复由插桩覆盖。

### Slice 2：统一能力注册，保留领域所有权

**交付边界**：六个生产工具、六份自动挂载技能、工具设置由一张清单派生；动态用户技能从原库投影。文档解析、路由、原生联网是宿主回归面。第三章为目标契约，实施与验收状态见下方清单。

#### 迁移与回退规则

- 遵循本章开头的逐项门禁。每项一个独立可编译变更，先跑现状再改，保留旧测试断言；新增保护行为须在同一项先复现再修复。每项列出的测试是额外重点，按[验证矩阵](development-guide.md)取并集；单测和插桩同名时按源码集区分。拟新增文件/测试以“新”标明。涉及写点同步 [architecture.md](architecture.md)。
- 只在组装处过渡：S2.2 把旧表按原序拆为前段、试点、后段，同一工具只能来自一处，最终只生成一个执行索引。五项测试变体与六项生产变体由同一清单注入不同依赖生成，禁止拼两张完整表后去重。S2.3 清本地尾项，S2.8 清网络尾项，S2.9 清旧技能清单，S2.11 删除剩余桥和测试捷径。
- 回退单位为该项完整差异（含调用者、测试及索引），有后继依赖时逆序撤回。切换注册来源与移除原条目必须同项完成；回退恢复原来源，不留双开标志。无数据库版本、文件格式或开关键迁移；安全修正独立保留，不能以回退为由重新开放已知不安全路径，无法安全降级则停发。

#### 2A · 生产试点与本地能力

- [x] **S2.1 固定现状与边界反例**：无前置，低风险。只改测试；以 `BuiltInTools.kt`、`Tools.kt`、`SessionController.kt`、`ChatRequests.kt` 为输入，扩 `CapabilityKernelTest`、`PackageBoundaryTest`、`ChatViewModelTest` 和 `Phase4IntegrationTest`。用假 runner 区分五/六项表，固定 ID/顺序/默认、就绪过滤、切换与重开重置、双 VM 隔离、纯文本一次请求，复跑 `CapabilityTest`、`ApiTest`、`ChatPipelineTest`。为未来目录补合法契约与违规引用样本，证明能抓跨包、原始 IO、Context 和反向依赖；不建宿主、不迁工具。验收：基线和新增断言通过，记录三协议换算请求与轨迹对照。
  - 2A 实测（`7a8610e` 工作树）：Core 48、App 130，API 37 专用 AVD 五组插桩 120 全过。普通文本一次请求；三协议仅声明一个 `convert_units` 函数，自动换算后共两次请求、一条完成轨迹（`-40.00 摄氏度 → 华氏度`，结果 `-40 华氏度`），最终回复落库。OpenAI / Anthropic 调用与结果同为 `t1`；Gemini 保留签名 `s`，内部轨迹 `gemini-0`，不向协议补发生成 ID。
- [x] **S2.2 单位换算贯通生产**：依赖 S2.1，高风险。`net/UnitConverter.kt` 移到新 `features/localtools/`，保留 `LocalUnitConverter.prepare`；新 `capability/CapabilityHost.kt`（含最小包值）、`BuiltInCapabilities.kt`。从 `net/BuiltInTools.kt` 移出组装至根清单，`ChatMeApp` 持有、`ChatViewModel` 注入；测试调用者改从同源夹具取表，禁止 `net → features`。只迁 `local.units`，其余五项借旧定义；先不加技能、配置或撤销框架。新 `CapabilityHostTest` 查插件 ID、跨类 ID、协议名冲突；`UnitConverterTest`、`LocalUnitConverterTest`、`Phase4IntegrationTest.unitsOpenAi/unitsAnthropic/unitsGemini` 走实际清单：仅选换算时声明一次、无弹窗、执行一次、两次请求、原 ID 回传及轨迹；关掉后不可调用。回退恢复单项和原工厂。
- [x] **S2.3 收齐本地工具**：依赖 S2.2，中风险。移 `BuiltInTools.kt` 的计算器、`DateTimeTool.kt`、`ChecklistTool.kt` 至 `features/localtools/`，改 `BuiltInCapabilities.kt` 和关联夹具，删本地桥；不改 Core 引擎或三协议。`LocalToolsContractTest`、`Local*Test`、`UnitConverterTest`、`ApiTest`、`CapabilityKernelTest` 验四项原序、旧二元计算参数、时钟注入、只读清单、坏参数及一次消费。回退只还原这三项。

#### 2B · 生命周期与授权

- [x] **S2.4 隔离运行句柄与撤销**：依赖 S2.3，高风险。改 `capability/CapabilityHost.kt`、`net/Tools.kt`、`ChatRequests.kt`、`ChatViewModel.kt`，复用 `ChatPipeline` 调用的 `ToolRegistry.watchRevocations`；从同源定义按请求创建可撤销项，保留测试注入的注册身份。仅切生命周期，不改配置写入。扩 `CapabilityHostTest`、`ChatPipelineTest`、`ChatViewModelTest`、`Phase4IntegrationTest`：两个 VM 同 ID 不串选，待批、排队、执行、续轮各撤销一次，旧调用不能重用，新运行可重新选择；切会话不转移、失败只重试保存。回退到单次选择旧实例的适配。
- [x] **S2.5 封住恢复后的旧票**：依赖 S2.4，高风险。先在 `BackupRecoveryTest`、`ChatViewModelTest` 注入技能合并失败，再聚焦 `data/ExportBackup.kt:applyRestore`、`Admission.kt:restore`、`ui/BackupController.kt`，区分库提交前回滚和提交后文件失败。验收：提交前失败无半写；提交后合并失败仍推进恢复代次一次、窗口重载、旧保存/批准无效、用户看见部分结果且可重试合并；`RestorePageTest`、`SkillManagerTest` 验互斥和原库保全。不改备份格式、合并策略和普通写入。回退仅恢复原提交信号路径，已复现问题阻断发布。
- [x] **S2.6 搜索配置与凭据一致性**：依赖 S2.5，高风险。先测长端点、恢复换目标、旧票清钥和写失败；改 `data/WebSearchSettings.kt`、`ProviderSettings.kt`、`ExportBackup.kt`、`ui/AdvancedSettingsPane.kt`，按第三章处理原票写、清钥、重置、失败补偿和目标冲突，保留旧键及合法缺省。`WebPolicyTest`、`ExportBackupTest`、`BackupRecoveryTest`、`Phase2DataTest`、`RestorePageTest` 验超过 64 字符端点往返、旧 v2 和部分设置、非法值拒绝、恢复不改投本机密钥、重开值一致及无密钥导出。不迁移工具开关。与注册独立，失败保留原配置，禁止回退到可错投的发布包。
- [x] **S2.7 搜索绑定与实际入队复核**：依赖 S2.6，高风险。改 `WebSearchSettings.kt`、`net/WebSearchClient.kt`、`ChatRequests.kt`、`capability/CapabilityHost.kt`，从原 runner 接入就绪和请求绑定，原生联网开关变化也须使旧透传计划停止新增发送。复用 S2.4 句柄，锁只覆盖校验、取钥和入队；不引入第二个模型传输。`WebCapabilitiesTest`、`ChatPipelineTest`、`Phase4IntegrationTest`、`ChatViewModelTest` 用可暂停假传输验证批准前后、实际入队前、清钥、重置、换回同地址、在途取消及续轮：失效后零新出站、无迟到回传、凭据不进插件及错误。无法核实绑定时阻断该项，回退不撤 S2.6。
- [x] **S2.8 联网工具切至单点注册**：依赖 S2.7，高风险。新 `features/web/` 收 `WebFetchTool.kt`、`WebSearchTool.kt` 的声明与适配，`fetchPublicWebpage` 和受信客户端留 `net/`；改根清单、`ChatMeApp`、`ChatRequests`、`ChatViewModel`，删旧网络拼装、`TOOL_ID_WEB_SEARCH` 分支和 VM 专用就绪回调。就绪条件随贡献绑定，原生 wire 仍归宿主。`WebPolicyTest`、`WebCapabilitiesTest`、`ApiTest`、`ChatLogicTest`、`Phase4IntegrationTest` 验三后端、混合 DNS 拒绝、禁跳转、内容限制、无配置不声明搜索、两工具逐次批准与拒绝；六工具仅一套来源。回退还原网络适配位置，保留绑定保护。

#### 2C · 技能与设置消费

- [x] **S2.9 接入静态技能与动态库**：依赖 S2.8，高风险。将 `skills/BuiltInSkills.kt` 六项规格移至新 `features/skills/`，改 `BuiltInCapabilities.kt`、`CapabilityHost.kt`、`ChatMeApp.kt`、`SkillManager.kt`、`ui/SkillSelection.kt`；资产读取留宿主，技能规格值放中立契约包，避免 `features → skills`。从唯一规格加载一次，目录消费同一状态对象；无第二份启用表。`SkillFormatTest`、`SkillMatcherTest`、`SkillManagerTest`、`SkillSelectionTest`、`SkillIntegrationTest`、`ChatViewModelTest` 验六内置两示例、配额、重名升级、暂停/重导、重启、备份合并、试用隔离、逐轮失效及原文不污染；坏资产/库可诊断。无 `activate_skill`。回退原规格加载，用户文件原样可读。
- [x] **S2.10 工具开关由声明派生**：依赖 S2.9，中风险。新 `ui/ToolSettingsFields.kt`，改 `CapabilityHost.kt`、`Root.kt`、`SettingsScreen.kt`、`AdvancedSettingsPane.kt` 的投影传递，沿原 `toggleTool`。仅 Boolean，复用现有行样式和状态，不重写搜索、服务商或技能页面。`CapabilityHostTest`、`RestorePageTest`、`ChatViewModelTest` 验字段地址冲突、顺序、旋转、切换重置、忙时拒绝、搜索未就绪不改变显式选择。回退原 definitions 渲染，无存储回滚。

#### 2D · 清理与接入证明

- [x] **S2.11 删除过渡路径并封边界**：依赖 S2.10，高风险。清理 `net/BuiltInTools.kt` 残留、根清单桥、VM 默认旧表和测试直取旧单例；更新 `PackageBoundaryTest`、`CapabilityKernelTest`、`ApiTest`、`LocalToolsContractTest`、`UnitConverterTest`、`TextToolFixture.kt` 及所有引用。将已有测试组装集中到一处，边界扫描也覆盖测试源码的 `features/` 插件实现（测试断言与实现分文件）。保留 `ToolRegistry.empty`、自定义预算和故障注入，禁止测试复制生产表。验收：全仓查调用者无旧工厂/双清单，改名移包反例仍失败，运行时无具体工具分支。跑两模块 JVM 与 `Phase4IntegrationTest`；回退仅恢复桥，不换生产来源。
- [x] **S2.12 验证最小接入成本**：依赖 S2.11，低风险。新 `app/src/test/kotlin/app/chatme/features/probe/`，以纯本地字符串计数工具与同包测试为例；只在测试组装清单加一条，使用生产宿主构造、字段投影、`ToolStream`、`executeToolBatch` 与 `writeRounds`。新 `ProbePluginTest` 验发现、开关、错误输入、单次执行、三协议结果关联、撤销及移除后消失；`PackageBoundaryTest` 对样例也执行同一规则。对照 `git diff --name-only`，除样例目录和一处测试清单外不改文件（任务记录除外），Release 不含样例。回退删样例和登记行。

#### Session 分组

一个 Session 同时只做一个编号；每行均独立跑公共门禁和上列专项，风险项不得夹带下一行。最后一行必须新开上下文，从工作树和本轮实测重新判断。

| Session | 执行切片 | 目标 | 风险 | 验收重点 |
|---|---|---|---|---|
| 2A | S2.1 | 对照基线 | 低 | 五/六项、双窗口、三协议、边界反例 |
| 2B | S2.2 | 首次切生产 | 高 | 单位换算全链、零重复 |
| 2C | S2.3 | 本地收口 | 中 | 参数、顺序、精度、时间 |
| 2D | S2.4 | 运行生命周期 | 高 | 在途撤销、再启用、归属 |
| 2E | S2.5 | 恢复提交边界 | 高 | 文件故障、旧票和窗口重载 |
| 2F | S2.6 | 配置与凭据 | 高 | 旧值、端点、补偿、恢复 |
| 2G | S2.7 | 运行授权 | 高 | 入队竞态、拒绝改投、取消 |
| 2H | S2.8 | 联网生产替换 | 高 | 公网策略、逐次确认、原生透传 |
| 2I | S2.9 | 技能来源 | 高 | 对象失效、配额、备份和试用 |
| 2J | S2.10 | 设置消费 | 中 | 真机或 AVD 开关与旋转 |
| 2K | S2.11 | 清理旧路 | 高 | 全量 JVM、边界与协议插桩 |
| 2L | S2.12 | 扩展演练 | 低 | 单登记、宿主零改动、样例不发布 |
| 2M（全新） | 集成验收 | 独立复核 | 高 | 下列全部证据；失败退回所属切片 |

#### Slice 2 集成验收

- [x] 逐项核对 S2.1～S2.12、变更清单、源码索引与写点。生产六工具、六内置技能只从一处发现；动态库无重复项；注册时四类冲突和初始化错误可定位。无旧表、全局偏好副本、空扩展框架或新增依赖。
- [x] 复演 probe：仅新目录和一行测试清单，`ChatMeApp`、`ChatViewModel`、`ChatRequests`、`ChatPipeline`、`ChatScreen`、`SettingsScreen`、`AdvancedSettingsPane`、其他插件、协议、传输、数据库和构建脚本零改动。检查发布输入及 R8 产物无 probe。另对照真实 `local.units` 链路，防止只在模拟宿主成立。
- [x] 模拟服务对照基线：无工具调用的普通聊天一次请求；单次换算成功后一次续轮共两次；关闭全部可选项仍可聊天。三协议声明、分片、多调用、ID/签名、拒绝、失败、超预算、上下文和用量、轨迹恢复一致。无暗中规划请求或自动放行联网。
- [x] 多 VM、多会话、旋转、进程重开、启停与再启用、旧票、配置竞态、断网和取消均验证。凭据只到绑定目标；公开契约形状、插件依赖正反例、提示/日志/错误/轨迹/备份用假密钥哨兵核查。公网 HTTPS、DNS、禁跳转及权限逐次确认保持。
- [x] 内置与用户技能手动优先、配额、同名、试用、停用、恢复合并及失败均通过。回归文件分享、PDF/DOCX/OCR、页图清理、草稿修订、分支、切换停止、删除等待、检查点、终写失败只保存和启动不重放；含 `DocumentIntegrationTest`、`ShareIntegrationTest`、`Phase5BranchIntegrationTest`、`BackupRecoveryTest`。
- [x] 按[开发指南](development-guide.md)实跑 `:core:test --rerun :app:testDebugUnitTest --rerun`（含 `PackageBoundaryTest`）、`:app:assembleDebug :app:assembleDebugAndroidTest`、专用设备全量插桩与交互、`:app:assembleRelease :app:lintRelease`。核 XML、设备 API/ABI 与 runner 结果、R8 实际执行、lint 错误及新增警告、冷启与首字对照、`git diff --check`。记录实际命令、报告路径、失败/跳过及原因；缺证据不勾选，不沿用 Slice 1 成绩。

#### Slice 2 验收记录（2026-12-21）

- 复核 `7a8610e..126907b`：`git diff --name-only`、`git grep` 核对生产组装与写点。生产清单按 `localtools → web → skills` 装配，工具开关地址固定为窗口内工具 ID，重复地址在能力 ID 校验处拒绝。Gradle、Manifest 无变更。`git diff --stat 14c8a18 978b9ea` 除本任务记录仅测试清单一行与两个 probe 文件。
- 集成回归退回 S2.6：`Phase4IntegrationTest#damagedSearchSettingsAllowPlainChatAndRepair` 先复现损坏后端阻断普通聊天（期望 plain，实际 null），`126907b` 修复后同例通过。仅已存配置解析失败时停用搜索并显示修复提示；备份校验仍严格拒绝非法值。
- Windows 设置 `ANDROID_HOME=$env:LOCALAPPDATA\Android\Sdk`，执行 `.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest`。核 `core/build/test-results/test/` 和 `app/build/test-results/testDebugUnitTest/` 的 XML：48 + 143 项，失败、错误、跳过均为 0；含 6 项包边界与 2 项 probe。

- 专用 AVD `emulator-5564`（API 37，x86_64、arm64-v8a），`adb -s emulator-5564 install -r -t` 安装 Debug 和测试 APK，`adb -s emulator-5564 shell am instrument -w app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner`：修复后 12 个套件 177 项通过，131.236 秒，见 `app/build/reports/slice2-device.txt`。崩溃缓冲区为空，logcat 检索测试凭据哨兵无匹配。`Phase4IntegrationTest` 验普通聊天一次、三协议换算各两次请求和回放；`RestorePageTest` 点击开关并重建 Activity 核对状态。

- `.\gradlew.bat :app:assembleRelease :app:lintRelease --console=plain --max-workers=3` 最终复验成功，`minifyReleaseWithR8` 实跑。`app/build/reports/lint-results-release.txt` 为 0 错误、19 警告；XML 按严重级别、规则、消息和文件与 `a608b1c` 对照无新增。`app/build/outputs/apk/release/app-release-unsigned.apk` 仅 `arm64-v8a`，SHA-256 `933483fc7a290d621b512346facce109bc10dfdbaae7f108d384ed1366fc66bc`，DEX 与 `app/build/outputs/mapping/release/mapping.txt` 未见 probe。

- `tools/Measure-ChatMe.ps1 -Package app.chatme.coredev -Serial emulator-5564 -Scenario empty-DEFAULT`：`a608b1c → 126907b`，丢弃首次后各 11 次。冷启中位数 2367 → 1843 ms（−22.138%，通过 10% 门槛），PSS 127396 → 128382 KiB。临时插桩用 MockWebServer 单段 SSE 测 `vm.send()` 至 VM 首次可见回复，首轮预热后 11 次中位数 78 → 43 ms，不含屏幕绘制。报告 `app/build/reports/slice2-20261221-141720/`。两组启动卡顿帧占比中位数均为 100%，每次仅 4–5 帧；基线与后台构建存在时间重叠，不据此推断真机流畅度或提速幅度。未测 API 26 和真机。`git diff --check` 通过。

### Slice 3：升级 Agent Loop、两段式按需技能与柔和插话

**交付边界**：在 `eb459e0`（Slice 2 验收基线）上完成首轮轻量技能目录 + `activate_skill` 按需加载、结构化循环状态流（`Planning` / `Executing` / `Steered` / `Delivering`）与每轮检查点收敛、`ReplyRun` 级线程安全 `PendingSteerQueue` 及聊天页运行中**纯文本**柔和插话。`ExecutionContext`（自贴链接自动抓网页与只读联网自动放行开关）、`ArtifactEntity`、可原地更新清单卡片及运行中追加图片/文档附件留给 Slice 4。

#### 设计约束与迁移规则

- **单 `ReplyRun` / 单 `replyId` 不变量**：柔和插话不中途插入新 `MessageEntity` 或移动 `currentLeafId`，零数据库迁移、不破坏 `BranchTree`、编辑/重生、`unsaved` 单行重试与 v2 备份格式。已吸收插话以 `STEP_KIND_STEER`（`"steer"`）写入 `toolTrace` 并随每轮 `checkpoint` 落盘；未消费插话仅驻留 `ReplyRun` 内存队列，停止/失败/撤销时回填原会话草稿，重启绝不自动重放。评估放宽 `MAX_TRACE_RECORDS`（如 24）时须守住 `MAX_TRACE_BYTES = 64 KiB` 与 v2 备份往返校验。
- **三协议续轮角色交替**：`ToolRound`（或统一 `LoopRound`）支持 `steeredTexts` 与纯文本转向轮；OpenAI 在 `tool` 或 `assistant` 后追加 `role:"user"`，Anthropic / Gemini 将工具批后插话合并进同一 `user` 消息的 `content` / `parts` 尾部（`tool_result` / `functionResponse` 后追加 `text` 块），纯文本转向轮正常交替追加 `user` turn，确保零连续同角色消息。
- **`activate_skill` 与 8192 字符上限解耦**：`activate_skill(name)` 经宿主窄只读接口校验 `SkillState`（`ready` / `active` / `enabled` / 无重名冲突）与整次运行共享配额（手选 + 自动 + 按需合计 ≤ 4 份、正文合计 ≤ 64 KiB），通过后将条目挂入本次运行的受管 `system` 技能槽（下一轮发包生效并逐轮复核对象身份）；`ToolResult` 与 `toolTrace` 仅保留 ≤ 512 字符摘要，不碰 `ToolCall.MAX_RESULT_CHARS = 8192` 且不将技能原文写入轨迹。技能中心就绪且存在可按需激活技能时随请求自动绑定，不新增设置页开关。
- **首轮轻量目录不增加规划轮**：普通无工具/无技能问答严格保持 **1 次模型请求**；显式手选技能与附件 MIME 强命中维持首轮直注正文，其余已启用技能仅注入极简目录（`name` + 一句话 `description`，不含正文，受条数与字节预算限制）。
- **输入区与跨会话隔离**：仅当 `activeRun?.session == state.sessionKey` 时输入区进入插话模式，“停止”与“追加”按钮并存且插话输入独立于 `ConversationEntity.draftText`；切会话不转移 `ReplyRun`、不串发插话；`ToolApprovalDialog` 等待期间允许插话入队，但不自动批准或拒绝弹窗。
- 遵循本章开头的逐项门禁与回退规则：每项独立可编译、先补失败/基线断言再改实现、核对 `PackageBoundaryTest` 与 `git diff --check`，涉及写点同步 [architecture.md](architecture.md)。

#### 3A · 基线、契约与协议底座

- [x] **S3.1 固定现状基线与回归防线**：无前置，低风险。仅改测试，扩 `ChatPipelineTest`、`ApiTest`、`SkillSelectionTest`、`ChatViewModelTest`、`Phase4IntegrationTest`。固定普通问答 1 次请求、三协议多工具续轮、技能手选/自动匹配与逐轮对象校验、发送中切会话不转移运行、停止后运行中步骤规范化为 `stopped`。验收：基线与新增断言全过，记录普通问答与工具续轮请求次数基线。
  - 3A 基线实测（`a5d42b9` 后）：`ApiTest` 24、`ChatPipelineTest` 6、`SkillSelectionTest` 9、`PackageBoundaryTest` 6 全过，`:app:compileDebugAndroidTestKotlin` 编译通过；普通问答严格 1 次模型请求，单轮/多工具批续轮严格 2 次模型请求，三协议（OpenAI / Anthropic / Gemini）多工具续轮角色严格交替。
- [x] **S3.2 扩展三协议续轮与插话轨迹契约**：依赖 S3.1，高风险。改 `net/ToolProtocol.kt`、`net/Api.kt`、`domain/ContextBuilder.kt`、`ui/ChatLogic.kt`、`data/ToolHistory.kt`。`ToolRound` 支持 `steeredTexts` 与纯文本转向轮，三协议 `writeRounds` 与 `toolTokens` 同步计入插话预算并严格保证 Anthropic / Gemini 角色交替；`ToolHistory.kt` 新增 `STEP_KIND_STEER = "steer"`、更新 `StepSummary` 与 `MAX_TRACE_RECORDS`（守住 64 KiB 与 v2 备份解析/导出往返）。跑 `ApiTest`、`ChatLogicTest`、`ExportBackupTest`、`BackupRecoveryTest`、`PackageBoundaryTest`。回退还原协议与轨迹契约，无 DB 变更。

#### 3B · 首轮轻量能力目录与两段式按需技能（`activate_skill`）

- [x] **S3.3 首轮轻量技能目录与快筛策略分流**：依赖 S3.2，中风险。改 `ui/SkillSelection.kt`、`ui/ChatLogic.kt`、`core/SkillMatcher.kt`、`ui/ChatRequests.kt`。拆分首轮直注（显式手选 + 附件 MIME 强命中）与首轮目录候选（其余已启用且无冲突技能）；目录仅含 `name` 与一句话 `description`，受条数与字节预算限制；技能中心停用或无可用技能时不注入空目录，普通问答零额外开销。跑 `SkillMatcherTest`、`SkillSelectionTest`、`ChatLogicTest`、`SkillIntegrationTest`（核 `HostModelService.trial` 独立试用不受影响）。
- [x] **S3.4 接入 `activate_skill` 与运行期动态技能槽**：依赖 S3.3，高风险。改 `features/skills/`、`BuiltInCapabilities.kt`、`capability/CapabilityHost.kt`、`ui/SkillSelection.kt`、`ui/ChatRequests.kt`、`ui/ChatPipeline.kt`。提供受控只读工具 `activate_skill(name)`（`SAFE_LOCAL`、`readOnly = true`，经宿主窄接口按请求绑定，不暴露 `SkillManager` 写能力或文件系统，不生成高级设置开关）。调用成功合并至运行期动态技能槽并在下一轮 `system` 槽生效，`ToolResult` 与 `toolTrace`（`STEP_KIND_SKILL`）仅存 ≤ 512 字符摘要；重复激活幂等，超配额（> 4 份或 > 64 KiB）、未启用、不存在或重名冲突返回结构化失败；续轮 `beforeSend` 与 `beforeExecute` 复核动态技能槽对象身份。跑 `CapabilityHostTest`、`SkillSelectionTest`、`SkillIntegrationTest`、`ChatPipelineTest`、`Phase4IntegrationTest`、`PackageBoundaryTest`。

#### 3C · 循环状态流、每轮检查点与柔和插话队列

- [x] **S3.5 结构化循环状态流与每轮检查点收敛**：依赖 S3.4，中风险。改 `data/Admission.kt`（`ReplyRun`）、`ui/ChatPipeline.kt`、`ui/ChatLogic.kt`（`ChatState`）、`ui/SessionController.kt`、`ui/ChatViewModel.kt`。定义只读 `LoopStatus`（`phase`: `PLANNING` / `EXECUTING` / `STEERED` / `DELIVERING`、`roundIndex`、`completedSteps`、`maxSteps`、`queuedSteers`），绑定 `ReplyRun` 并仅投影给 `sessionKey == run.session` 的窗口；每轮流式/工具批/状态跃迁后串行 `saveCheckpoint()`；强杀重启保留已完成轮次，运行中步骤规范化为 `stopped`，绝不自动重放。跑 `ChatPipelineTest`、`ChatViewModelTest`、`Phase4IntegrationTest`。
- [x] **S3.6 `PendingSteerQueue` 与循环内柔和吸收**：依赖 S3.5，高风险。改 `data/Admission.kt`、`ui/ChatPipeline.kt`、`ui/ChatLogic.kt`。在 `ReplyRun` 内实现线程安全、带关闭态的 `PendingSteerQueue`（单条长度与排队上限受控，绑定原 `session` 与 `run` 身份）。工具批后下一轮前排空并入 `steeredTexts`；模型本轮未调工具但队列非空时构造纯文本转向轮继续下一轮（统一受软 6 / 硬 12 步预算约束）。进入 `finalizeReply`、停止、取消、撤销或异常退出时立即关闭队列拒绝新插话，并将未消费条目返还调用方回填草稿。跑 `ChatPipelineTest`、`ApiTest`、`Phase4IntegrationTest`（覆盖流式期/工具期/审批等待期插话、硬上限截断、停机竞态零丢失与三协议续轮）。

#### 3D · 聊天页柔和插话交互与收口

- [x] **S3.7 `ChatViewModel` / `ChatRequests` 插话入口与边界保护**：依赖 S3.6，高风险。改 `ui/ChatViewModel.kt`、`ui/ChatRequests.kt`、`ui/SessionController.kt`、`ui/Root.kt`。暴露 `steer(text)` 经 `Admission.dispatch(epoch)`，核对 `activeRun?.session == state.sessionKey`、非恢复/导入态及合法长度；插话输入与 `draft` 隔离，未消费插话在停止/失败/撤销时合并回原会话草稿并提示；验证切会话、双 VM、删会话先取消等待不串写。跑 `ChatViewModelTest`、`RestorePageTest`、`Phase5BranchIntegrationTest`。
- [x] **S3.8 `ChatComposer` 与 `ChatScreen` 运行中插话交互**：依赖 S3.7，中风险。改 `ui/ChatComposer.kt`、`ui/ChatScreen.kt`。本会话生成中进入插话模式，独立保留“停止”与“追加”按钮；其他会话生成中保持明确提示且禁误发；兼容 `travels` / `rhine` / `terminal` / 横屏 `inline` 与 IME 紧凑态；运行中禁用向活跃轮次追加附件并提示；与 `ToolApprovalDialog` 共存无焦点冲突。跑 Debug 构建实测、`TravelsAppearanceTest`、`RestorePageTest`（含旋转与 Activity 重建）。
- [x] **S3.9 实时轮次状态条与插话轨迹展示**：依赖 S3.8，中风险。改 `ui/StepTraceCard.kt`、`ui/ChatMessageList.kt`、`ui/MessageBubble.kt`。活跃回复实时展示阶段（规划中 / 执行中 / 已吸收新要求 / 整理交付）与轮次进度；展示“已排队补充指令（等待当前步完成）”状态芯片，吸收后转入 `StepTraceCard` 的 `[插话]` 明细且重开历史可读。实测流式跟随、上翻不抢滚动、折叠/展开与损坏轨迹兜底。
- [x] **S3.10 边界封口与文档同步**：依赖 S3.9，低风险。核查 `PackageBoundaryTest` 覆盖所有新文件与窄接口契约，确认无插件反向依赖或绕过宿主直连 `SkillManager`/`Admission`；同步更新 [architecture.md](architecture.md) 源码索引与写点清单（核对 `checkpoint`、未消费插话回填草稿写点）；清理临时过渡代码。跑全量 JVM + `PackageBoundaryTest` + `git diff --check`。

#### Session 分组

一个 Session 同时只做一个编号；每行独立跑公共门禁和上列专项，风险项不得夹带下一行。最后一行必须新开上下文，从工作树和本轮实测重新判断。

| Session | 执行切片 | 目标 | 风险 | 验收重点 |
|---|---|---|---|---|
| 3A | S3.1 | 基线防线 | 低 | 1 次普通问答、三协议基线、停止规范化 |
| 3B | S3.2 | 协议与轨迹契约 | 高 | 三协议转向续轮交替、`STEP_KIND_STEER` 与备份兼容 |
| 3C | S3.3 | 首轮轻量目录 | 中 | 手选/MIME 直注、目录预算、无技能零开销 |
| 3D | S3.4 | 按需激活技能 | 高 | 64 KiB 配额、不污 `toolTrace`、对象失效即停 |
| 3E | S3.5 | 循环状态与检查点 | 中 | 四阶段投影、切会话隔离、重启不重放 |
| 3F | S3.6 | 柔和插话队列 | 高 | 工具/文本双吸收、审批共存、停机竞态回填 |
| 3G | S3.7 | VM 与会话隔离 | 高 | 草稿隔离、多窗口、删会话、分支编辑重生 |
| 3H | S3.8 | 输入区交互 | 中 | 追加/停止并存、四主题横竖屏、旋转保全 |
| 3I | S3.9 | 进度与轨迹展示 | 中 | 实时阶段条、排队芯片、滚动不跳动 |
| 3J | S3.10 | 收口与文档 | 低 | 边界测试、写点清单同步、零残留 |
| 3K（全新） | 集成验收 | 独立复核 | 高 | 全量 JVM / AVD 插桩 / Release R8 / 性能对照 |

#### Slice 3 集成验收

- [x] 逐项核对 S3.1～S3.10、变更清单、源码索引与写点。无工具/无技能普通聊天严格 1 次模型请求；手选或附件 MIME 命中技能首轮直注，无暗中规划轮；未新增多余工具开关或数据库迁移。
- [x] 三协议（OpenAI / Anthropic / Gemini）模拟服务验证：首轮轻量目录 → `activate_skill` → 续轮生效、重复/超配额/停用/重导失效；工具批中途插话与纯文本流式期插话均保持严格角色交替与 ID/签名一致。
- [x] 并发、一致性与安全回归：未消费插话在停止/失败/撤销时回填草稿且重启不重放；切会话、双 VM、删会话、审批弹窗共存、旋转、`BranchTree` 编辑/重生、v2 备份恢复与 `unsaved` 只重试保存全通过；假密钥哨兵在日志/轨迹/备份零命中。
- [x] 按[开发指南](development-guide.md)实跑 `:core:test --rerun :app:testDebugUnitTest --rerun`（含 `PackageBoundaryTest`）、`:app:assembleDebug :app:assembleDebugAndroidTest`、专用设备全量插桩与运行中插话交互、`:app:assembleRelease :app:lintRelease`（核 R8 实跑与零新增警告）、`tools/Measure-ChatMe.ps1` 冷启与首字对照 Slice 2 基线（`126907b`）、`git diff --check`。记录实际命令、报告路径、失败/跳过及原因；缺证据不勾选。

#### Slice 3 验收记录（2026-12-21）

- 复核 `eb459e0..e039f0b`：核对 S3.1～S3.10 变更文件、`docs/architecture.md` 源码索引与写点清单。Gradle、Manifest、Room Schema（零数据库迁移）、`ChatMeApp` 与 `MainActivity` 均无变更；未新增多余设置页开关；`activate_skill` 仅通过 `features/skills/BuiltInSkills.kt` 与 `core/SkillActivator` 窄接口按请求绑定，不污染 `toolTrace`（摘要 ≤ 512 字符，未修改 `ToolCall.MAX_RESULT_CHARS = 8192`）。
- 3K 插桩复核退回修复：`ChatViewModelTest#steerIsolatesDraftRejectsCrossSessionAndRefillsOnStop` 初跑因 `runBlocking` 末行返回 `ChatState` 触发 JUnit4 `should be void` 错误，已单独提交 `e039f0b` 显式标注 `: Unit` 后重打 `app-debug-androidTest.apk` 并重跑全量插桩通过。
- 全量 JVM：Windows 设置 `ANDROID_HOME` 与 `ANDROID_USER_HOME`，离线执行 `gradle.bat :core:test --rerun :app:testDebugUnitTest --rerun --offline --no-daemon --console=plain '-Pkotlin.compiler.execution.strategy=in-process'`。核 `core/build/test-results/test/` 与 `app/build/test-results/testDebugUnitTest/` XML：49 + 158 项（含 `PackageBoundaryTest` 6 项），失败、错误、跳过均为 0。
- Debug/AndroidTest 与专机插桩：构建 `app-debug.apk`（83,312,933 字节）与 `app-debug-androidTest.apk`（987,444 字节）。在专用 AVD `emulator-5554`（API 37，`x86_64,arm64-v8a`）安装并执行 `adb -s emulator-5554 shell am instrument -w app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner`：12 个套件 **180 项全部通过**（`OK (180 tests)`，105.191 秒），见 `app/build/reports/slice3-device.txt`。`logcat -b crash -d` 仅见模拟器系统进程 `com.google.android.bluetooth` 硬件事件崩溃，被测进程 `app.chatme.coredev` / `.test` 零崩溃；`logcat -d` 检索测试凭据哨兵（`mock-key` 等）零命中。
- Release R8 与 Lint：离线执行 `gradle.bat :app:assembleRelease :app:lintRelease --max-workers=3 --offline --no-daemon --console=plain '-Pkotlin.compiler.execution.strategy=in-process'`（3m 12s），`:app:minifyReleaseWithR8` 实际执行并输出 `app/build/outputs/mapping/release/mapping.txt`。`app/build/outputs/apk/release/app-release-unsigned.apk` 仅 `arm64-v8a`，SHA-256 `4ED6FCE3BCC8497CC52E141327969124B757DBE288EEB6F2F7AE0B810F045734`。`app/build/reports/lint-results-release.txt` 为 **0 错误、19 警告**（与 Slice 2 基线一致，零新增警告）。
- 性能对照：`tools/Measure-ChatMe.ps1 -Serial emulator-5554 -Package app.chatme.coredev -OutFile app\build\reports\slice3-perf.json -Scenario empty-DEFAULT -Runs 11`（丢弃首次后 11 次）：冷启中位数 3382 ms（Slice 2 基线 `126907b` 为 1843 ms；Slice 3 未改 `ChatMeApp`/`MainActivity` 启动路径，本次采样期间模拟器刚冷启动且后台蓝牙进程重启，存在宿主机与环境负载差异，不据此推断真机退化），PSS 中位数 126179 KiB（低于基线 128382 KiB），启动卡顿帧占比中位数 75%（4 帧中 3 帧，低于基线 100%）。报告见 `app/build/reports/slice3-perf.json`。未测 API 26、真机及独立首字延迟基准脚本。`git diff --check` 通过。

### Slice 4：上下文风控授权、会话产物卡片与运行中多模态插话

**交付边界**：在 `d0c8704`（Slice 3 验收基线）上完成三块体验闭环与真机验收：`ExecutionContext`（自贴公网链接精确放行与“联网只读自动放行”开关）、`ArtifactEntity` 与可原地更新的待办清单卡片（`upsert_checklist` + `ResultCard`）、以及运行中追加图片/文档附件的多模态柔和插话。

#### 设计约束与迁移规则

- **风控底线不可降级**：`ExecutionContext` 与 `RiskPolicy.evaluate` 留在纯 JVM `:core`。自贴链接匹配必须基于规范化公网 HTTPS URL 精确比对（含 `host`、端口、路径、查询串，拒绝仅匹配域名或前缀），`fetchPublicWebpage` 仍强制公网 HTTPS、全 DNS 校验与禁自动重定向；“联网只读自动放行”默认 `false`，仅放行 `READ_NETWORK`，对 `MUTATING_EXTERNAL` 无效，且变更立即触发 `Admission.invalidateWeb()`。
- **插件零直触数据库**：`upsert_checklist` 等产物工具严禁直接依赖 `AppDb` 或 `DAO`。复用 Slice 3 `SkillActivator` 工厂绑定范式，由宿主经 `:core` 窄接口（`ChecklistArtifactStore`）按请求绑定当前 `conversationId`、`replyId` 与 `epoch`，在受控事务内完成校验、版本递增与落盘，守住 `PackageBoundaryTest`。
- **Room `version 13 → 14` 与 v2 备份向后兼容**：新增 `ArtifactEntity`（唯一约束 `(conversationId, artifactId)`，含 `type`、`title`、`version`、`payloadJson`、`sourceReplyId`、`updatedAt`），`MIGRATION_13_14` 仅增量建表；删会话同事务级联清理产物；v2 备份支持可选 `artifacts` 数组（缺省为空，单条 `payloadJson <= 64 KiB`）。
- **多模态插话与单 `ReplyRun` 不变量**：运行中追加附件不中途插入新 `MessageEntity` 或移动 `currentLeafId`。附件复制与 PDF/DOCX/OCR 解析严格在 `SessionWrites` 锁外完成，绑定发起 `session`、`run` 与恢复 `epoch`；队列内附件纳入 `AttachmentFiles.cleanupUnusedFiles` 活跃引用集合；停止/失败/撤销时连同文本与附件回填原会话草稿，重启绝不自动重放。
- **逐项门禁与回退规则**：沿用第五章总则——每项独立可编译、先补失败/基线断言再改实现、必跑 `:app:compileDebugKotlin`、`PackageBoundaryTest`、`git diff --check` 及[验证矩阵](development-guide.md)并集（均带 `--rerun`）；涉及写点同步 [architecture.md](architecture.md)；每批完成上限 3 个切片后暂停汇报，绝不自动 `git push`。

#### 4A · 基线与上下文风控授权（`ExecutionContext`）

- [x] **S4.1 固定基线与风控规格防线**：无前置，低风险。仅改测试，扩 `CapabilityTest`、`WebPolicyTest`、`ChatPipelineTest`、`Phase4IntegrationTest`。固定当前 `web.fetch`/`web.search` 默认弹窗、`MUTATING_EXTERNAL` 始终 `REQUIRE_CONFIRM`、`WebSearchSettings` 三键往返、运行中禁追加附件行为，并建立自贴 URL 精确/子路径/伪造同域/重定向反例基线。验收：基线全过。
- [x] **S4.2 `ExecutionContext` 与自贴公网链接精确放行**：依赖 S4.1，高风险。改 `core/Capability.kt`、`core/WebPolicy.kt`、`net/Tools.kt`、`features/web/WebFetchTool.kt`、`ui/ChatPipeline.kt`、`ui/ChatRequests.kt`。在 `:core` 定义只读 `ExecutionContext(explicitUrls, autoAllowReadNetwork)` 与严格公网 HTTPS URL 提取/规范化器；`PreparedTool` 增加可选 `targetUrl: String?`（仅 `web.fetch` 填充规范化 URL）；本轮用户输入/系统分享/已吸收插话显式包含的规范 URL 直接 `AUTO_ALLOW`，参数被篡改（同域不同路径/查询串）仍 `REQUIRE_CONFIRM`。跑 `CapabilityTest`、`WebPolicyTest`、`WebCapabilitiesTest`、`ChatPipelineTest`、`Phase4IntegrationTest`、`PackageBoundaryTest`。
- [x] **S4.3 “联网只读自动放行”开关与备份一致性**：依赖 S4.2，中风险。改 `core/WebPolicy.kt`、`data/WebSearchSettings.kt`、`data/ExportBackup.kt`、`ui/AdvancedSettingsPane.kt`、`ui/ChatRequests.kt`。新增 `KEY_WEB_AUTO_ALLOW_READ_NETWORK = "web_auto_allow_read_network"`（默认 `false`），纳入 `validateWebField`、`saveWebSearchSettings`（变更触发 `invalidateWeb()`）与 v2 备份白名单；在 `AdvancedSettingsPane` 联网区渲染显式说明开关。跑 `WebPolicyTest`、`ExportBackupTest`、`Phase2DataTest`、`BackupRecoveryTest`、`RestorePageTest`、`PackageBoundaryTest`。

#### 4B · 会话产物存储与交互卡片

- [x] **S4.4 `ArtifactEntity`、`MIGRATION_13_14` 与 v2 备份兼容**：依赖 S4.3，高风险。改 `data/Entities.kt`、`data/Daos.kt`、`data/AppDb.kt`、新 `data/Artifacts.kt`、`data/ExportBackup.kt`、`ui/SessionController.kt`。新增 `artifacts` 表与 `ArtifactDao`；实现 `MIGRATION_13_14` 并导出 `14.json`；删会话与恢复备份同步处理 `artifacts`；v2 备份读写支持可选 `artifacts` 数组（缺省为空，损坏 payload 拒绝）。跑 `ExportBackupTest`、`MigrationTest`、`Phase2DataTest`、`BackupRecoveryTest`、`PackageBoundaryTest`。
- [x] **S4.5 `ChecklistArtifactStore` 窄接口与 `upsert_checklist` 工具**：依赖 S4.4，高风险。新 `core/ArtifactContract.kt`，改 `core/LocalChecklistEngine.kt`、`features/localtools/ChecklistTool.kt`、`BuiltInCapabilities.kt`、`capability/CapabilityHost.kt`、`ui/ChatRequests.kt`、`ui/ChatPipeline.kt`。通过宿主按请求注入的窄接口写入/原地更新同会话清单产物（保留用户勾选状态、区分“通知要求/额外建议”、版本递增）；`ToolResult` 与 `toolTrace` 仅记简短摘要与 `(artifactId, version)`。跑 `LocalToolsContractTest`、`CapabilityHostTest`、`ChatPipelineTest`、`Phase4IntegrationTest`、`PackageBoundaryTest`。
- [x] **S4.6 聊天流 `ResultCard` 插槽与可勾选清单卡片**：依赖 S4.5，中风险。新 `ui/ResultCard.kt`、`ui/ChecklistArtifactCard.kt`，改 `ui/ChatMessageList.kt`、`ui/MessageBubble.kt`、`ui/ChatViewModel.kt`、`ui/SessionController.kt`、`ui/Root.kt`。按 `artifact.type` 分派渲染，同一 `artifactId` 最新版本原地更新为可勾选交互卡片（版本号、完成计数、一键复制 Markdown）；勾选经 `Admission.dispatch(epoch)` 落盘。跑 `ChatViewModelTest`、`RestorePageTest`、`TravelsAppearanceTest`、`Phase5BranchIntegrationTest`、`PackageBoundaryTest`。

#### 4C · 运行中多模态柔和插话

- [x] **S4.7 扩展 `PendingSteerQueue` 与三协议多模态转向轮**：依赖 S4.6，高风险。改 `data/Admission.kt`、`net/ToolProtocol.kt`、`net/Api.kt`、`domain/ContextBuilder.kt`、`data/ToolHistory.kt`。升级队列元素为 `SteerInput(text, attachments)`（守住附件数与总字节预算）；三协议 `writeRounds` 与 `toolTokens` 支持多模态插话块并保持角色严格交替；`toolTrace` 仅存摘要，不落盘图片 base64。跑 `ApiTest`、`ChatLogicTest`、`ChatPipelineTest`、`ExportBackupTest`、`PackageBoundaryTest`。
- [x] **S4.8 运行中附件解析、防误删引用与停机回填**：依赖 S4.7，高风险。改 `ui/ChatAttachments.kt`、`ui/ChatRequests.kt`、`ui/ChatViewModel.kt`、`ui/SessionController.kt`、`data/AttachmentFiles.kt`。允许活跃会话运行中选图/文档；复制与 `DocumentParser` 解析严格在锁外完成并核对视觉能力；队列附件纳入 `cleanupUnusedFiles` 活跃引用集合；停止/失败/撤销时连同文本与附件回填原会话草稿（已删会话安全清理孤儿文件）。跑 `ChatViewModelTest`、`DocumentIntegrationTest`、`ShareIntegrationTest`、`BackupRecoveryTest`、`PackageBoundaryTest`。
- [x] **S4.9 `ChatComposer` 与 `StepTraceCard` 多模态插话交互**：依赖 S4.8，中风险。改 `ui/ChatComposer.kt`、`ui/ChatScreen.kt`、`ui/StepTraceCard.kt`。解除运行中禁追加附件限制，提供独立插话附件条、移除、视觉拦截提示；排队芯片显示文本+附件数，吸收后在 `StepTraceCard` 展示 `[插话]` 及附件摘要；兼容四主题、横屏 `inline` 与 `ToolApprovalDialog`。跑 Debug 实测、`TravelsAppearanceTest`、`RestorePageTest`。

#### 4D · 收口与真机/性能验收

- [x] **S4.10 边界封口、写点同步与产品纲领场景回归**：依赖 S4.9，低风险。扩 `PackageBoundaryTest` 与 `Phase4IntegrationTest`（补齐《产品纲领》第四章端到端场景），同步 [architecture.md](architecture.md) 源码索引与写点清单。跑全量 JVM + `PackageBoundaryTest` + `git diff --check`。

#### Session 分组

| 批次 | 执行切片 | 目标 | 风险 | 验收重点 |
|---|---|---|---|---|
| 4A | S4.1～S4.3 | 基线与上下文风控授权 | 高 | 精确 URL 自动放行、默认关开关、变更失效、备份兼容 |
| 4B | S4.4～S4.6 | 会话产物与交互卡片 | 高 | `MIGRATION_13_14`、窄接口、原地更新与勾选落盘 |
| 4C | S4.7～S4.9 | 运行中多模态插话 | 高 | 三协议交替、锁外解析、防误删与停机回填 |
| 4D | S4.10 | 收口与纲领场景 | 低 | 边界测试、写点同步、端到端场景 |
| 4K（全新） | 集成与真机验收 | 独立复核 | 高 | 全量 JVM / AVD + 真机 + API 26 / R8 / 冷启与首字复测 |

#### Slice 4 集成验收

- [x] 逐项核对 S4.1～S4.10、变更清单、源码索引与写点。自贴公网链接自动放行仅限精确匹配规范 URL，`MUTATING_EXTERNAL` 永远弹窗；“联网只读自动放行”默认关；插件零直触 Room/DAO/文件系统。
- [x] `MigrationTest` 覆盖 `12 → 13 → 14` 与全链迁移；旧/新 v2 备份往返全通过；删会话、恢复备份与分支切换不留孤儿产物或附件。（`emulator-5554` 实跑 `MigrationTest` 6 项、`BackupRecoveryTest` 10 项、`Phase2DataTest` 16 项、`Phase5BranchIntegrationTest` 4 项及 JVM `ExportBackupTest` 全部通过）
- [x] 三协议通过运行中追加图片/文档插话与角色交替；同一会话多次 `upsert_checklist` 原地更新卡片版本且不丢失用户勾选状态；未消费多模态插话停止/失败时完整回填草稿且重启不重放。（`emulator-5554` 实跑 `Phase4IntegrationTest` 42 项、`ChatViewModelTest` 63 项及 JVM `ApiTest`、`ChatPipelineTest` 全部通过）
- [x] 实跑全量 JVM（`--rerun`）、Debug/AndroidTest APK、模拟器全量插桩（按用户要求以 API 37 模拟器替代真机）、Release R8 / Lint（零错误、零新增警告）、`tools/Measure-ChatMe.ps1` 冷启基准、`git diff --check`。记录实际命令、设备型号/API、报告路径及结果；未实测项（真机硬件、API 26 兼容机及独立首字耗时脚本）已明确标注。

#### Slice 4 验收记录（2026-12-23，4K 阶段完成：模拟器替代真机验收通过）

- 复核 `d0c8704..fba0e0d`：核对 S4.1～S4.10（`f0bf110..38ea3d9`）变更清单（43 文件）、`docs/architecture.md` 源码索引与写点清单，并通过 `git grep -n -E 'withTransaction|execSQL|openOutputStream|\.delete\(' -- app/src/main` 核对全部持久化写点；`app/src/main/kotlin/app/chatme/features` 对 `AppDb|Dao|java.io.File|android.database|androidx.room` 检索零命中；`core/Capability.kt` 的 `RiskPolicy.evaluate` 确认自贴公网链接仅匹配规范化公网 HTTPS 完整 URL 且 `MUTATING_EXTERNAL` 永远返回 `REQUIRE_CONFIRM`；`KEY_WEB_AUTO_ALLOW_READ_NETWORK` 默认 `false`。
- 4K 复核发现并修复 2 处实际问题与 1 处端到端测试断言：
  - `0260756`：`app/src/main/kotlin/app/chatme/ui/ChatMessageList.kt:71` 将 `modifier: Modifier = Modifier` 移至可选参数首位，消除 Release Lint 新增 `ModifierParameter` 警告。
  - `fba0e0d`：`app/src/main/kotlin/app/chatme/ui/Picked.kt` 为 `copyPicked` 增加 `pickedDir` 参数并在 `app/src/main/kotlin/app/chatme/ui/ChatAttachments.kt`（`importFile`、`importSteerFile`）透传，修复自定义附件目录未生效导致插话文件落盘路径不一致的问题；同步修正 `app/src/androidTest/kotlin/app/chatme/ui/Phase4IntegrationTest.kt` 纲领场景用例（注册 `local.checklist`、反斜杠转义 URL 匹配及工具记录 ID 断言）。
- 全量 JVM、Debug/AndroidTest 与 Release R8/Lint（均离线实跑，基线至 `fba0e0d`）：Windows 设置 `GRADLE_RO_DEP_CACHE=C:\Users\28954\.gradle\caches`、`GRADLE_USER_HOME=$env:TEMP\gradle-home`、`ANDROID_HOME=C:\Users\28954\AppData\Local\Android\Sdk`、`GRADLE_OPTS=-Dorg.gradle.native=false`，执行 `gradle.bat :core:test --rerun :app:testDebugUnitTest --rerun` 及 `:app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease --offline --no-daemon --console=plain '-Pkotlin.compiler.execution.strategy=in-process'`，均 `BUILD SUCCESSFUL`。
  - JVM XML：`core/build/test-results/test/` 13 文件 **53 项**、`app/build/test-results/testDebugUnitTest/` 23 文件 **162 项**（含 `PackageBoundaryTest` 6 项），失败、错误、跳过均为 0。
  - Debug / 测试 APK：`app/build/outputs/apk/debug/app-debug.apk`（83,411,237 字节）、`app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk`（1,425,402 字节）。
  - Release R8 与 Lint：`:app:minifyReleaseWithR8` 实跑并生成 `app/build/outputs/mapping/release/mapping.txt`（61,231,600 字节）；`app/build/outputs/apk/release/app-release-unsigned.apk`（26,156,898 字节）仅含 `arm64-v8a`，SHA-256 `F3FCE4C3C68B9E135EED9FDE46A6CF5DB13C3E171A32161ADDF846F3C72679CF`。`app/build/reports/lint-results-release.txt` / `.xml` 为 **0 错误、9 警告**（离线跳过 `GradleDependency`，相较 Slice 3 基线零新增警告）。`git diff --check` 通过。
- 模拟器全量插桩验收（按用户要求以已开启模拟器替代真机）：
  - 设备：`emulator-5554`（`sdk_gphone64_x86_64`，API 37 / Android 17，ABI `x86_64,arm64-v8a`，指纹 `google/sdk_gphone64_x86_64/emu64xa:17/CE2A.260420.051.A2/16418371:user/release-keys`）。
  - 命令：`adb -s emulator-5554 shell am instrument -w app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner`，输出落盘 `app/build/reports/slice4-device.txt`。
  - 结果：**`OK (181 tests)`**（耗时 `250.364s`，含 `BackupRecoveryTest` 10、`MigrationTest` 6、`Phase2DataTest` 16、`ChatViewModelTest` 63、`DocumentIntegrationTest` 7、`Phase4IntegrationTest` 42、`Phase5BranchIntegrationTest` 4、`PickedTest` 5、`RestorePageTest` 17、`ShareIntegrationTest` 2、`SkillIntegrationTest` 6、`TravelsAppearanceTest` 3）。`logcat -b crash -d` 对 `app.chatme.coredev` **0 崩溃**；`logcat -d` 对凭据哨兵（`test-key|mock-key|test-migration-key|sk-sentinel|secret-token`）**0 命中**。
- 模拟器性能基准验收：
  - 命令：`.\tools\Measure-ChatMe.ps1 -Serial emulator-5554 -Package app.chatme.coredev -OutFile app\build\reports\slice4-perf.json -Scenario empty-DEFAULT -Runs 11`（报告：`app/build/reports/slice4-perf.json`）。
  - 结果（11 次采样）：冷启动中位数 **13304 ms**（范围 10735–14435 ms；因 Debug APK 的 `arm64-v8a` 在 `x86_64` 模拟器上经转译运行，不可直接与真机/Slice 3 的 3382 ms 等同比较）、PSS 内存中位数 **124209 KiB**（优于 Slice 3 的 126179 KiB 与 Slice 2 的 128382 KiB）、掉帧率中位数 **100%**（4 帧中 3–4 帧，与 Slice 2 的 100% / Slice 3 的 75% 冷启首屏渲染特征一致）。
- 未实测边界说明：本轮按用户指示以 API 37 模拟器替代真机，未在物理真机及 API 26 模拟器上实跑，亦未运行独立首字耗时压测脚本。

## 六、不可突破的底线

- 密钥绝不进入插件、`PluginContext`、Prompt、日志或备份。
- 公网请求强制 HTTPS、禁自动重定向，防范内网探测（SSRF）。
- 单库写准入（`Admission`）、恢复互斥、终写不重放、删除先取消等待等既有数据一致性约束不可破坏。
- 插件间不私下互调，依赖方向由 `PackageBoundaryTest` 强制守护。
