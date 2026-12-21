# ChatMe 乐高插件架构与循环 Agent 改造方案

> **定位**：面向能拿到大模型 API 的普通用户，提供开箱即用的手机 AI 助手。
> **核心方向**：**乐高式内部插件化**（功能按业务闭环拆分为最小独立单元、统一注册即上线）+ **可中途插话的循环式 Agent（Agent Loop）**。

本方案取代原 `core-2.0-plan.md`、`internal-plugin-guide.md` 与 `skill-center.md`，作为后续所有改造切片的唯一权威蓝图。

## 一、三大核心设计约束

1. **中途插话采用“柔和插话（Soft Steering）”**：用户在大模型循环执行期间发送新要求时，不强行掐断正在执行的工具或请求，而是等当前这一小步完成后，在下一轮循环开始前将新要求注入上下文，顺着当前进度继续推进。
2. **积木间严格隔离（不私下互调）**：工具与能力模块之间禁止直接互相调用。跨能力协作一律经由宿主总控中转、标准会话产物（Artifact）共享，或由大模型在下一轮 Loop 中串联，避免网状耦合与越权。
3. **面向开发者内部演进的插件化**：所有插件随 APK 编译，聚焦清晰边界、低成本新增与低维护成本；暂不引入第三方动态脚本沙箱或外部插件商店。

## 二、总体目标架构

```text
L4 交互壳层（瘦身后的 ChatScreen / 分域设置页 / 卡片插槽 / 实时状态条）
   ↓ 发送指令、柔和插话、订阅状态流
L3 循环运行时（AgentLoop / 柔和插话队列 / 轮次状态发布 / 每轮落盘检查点）
   ↓ 统一查询与按需激活
L2 统一能力中心（CapabilityHost / CapabilityRegistry / PluginContext / 声明式设置渲染）
   ↓ 单点注册（listOf(DocumentsPlugin, WebPlugin, LocalToolsPlugin, RoutingPlugin, ...)）
L1 独立业务能力包（features/*：按业务闭环封装 Tool + Skill + InputProcessor + SettingSchema + Card）
   ↓ 读写准入与三协议传输
L0 可靠底座（AppDb / Admission / SessionWrites / ReplyStore / ModelTransport / Api / Keys）
```

## 三、四大核心改造模块

### 1. 统一能力内核（注册即上线）

彻底结束当前工具（`BuiltInTools`）、技能（`SkillManager`）、文档解析（`DocumentParser`）、路由（`ModelResolver`）四套系统割裂的状态。

- **统一宿主 `CapabilityHost`**（由 `ChatMeApp` 持有唯一实例）：
  - 真正启用 `core/Capability.kt` 中的 `CapabilityRegistry`，启动时一次性注册全部能力并校验 ID 唯一性。
  - 统一管理 5 类标准插槽：`TOOL`、`SKILL`、`INPUT_PROCESSOR`、`SETTING_SCHEMA`、`RESULT_CARD`（外加可选扩展如 `ModelResolver`）。
  - 所有能力的开关状态收口到统一配置键空间（`cap.enabled.<id>`），消除分散开关。
- **受控上下文 `PluginContext`**：
  - 替代 `createBuiltInTools(webSearchRunner = ...)` 这类不断膨胀的硬传参工厂。
  - 只暴露受控安全接口：只读设置读取（`readSetting`）、公网 HTTPS 客户端工厂（`publicHttpClient`）、只读 Asset 读取（`openAsset`）、受限会话产物读写。
  - **严禁暴露 `Keys`、原始 `AppDb` 或 Android `Context`**，守住密钥与数据隔离底线。
- **能力包 `CapabilityPlugin` 契约**：
  - 每个业务能力包在 `app/src/main/kotlin/app/chatme/features/<name>/` 独立成目录，实现 `register(ctx: PluginContext, sink: CapabilitySink)`，一次性注册自己的工具、内置 `SKILL.md`、输入处理器、设置项声明与自定义卡片。
  - 上新功能原则：**按“能独立办成一件用户事”定粒度**（避免拆成过碎的函数级积木）；新增功能只需新建目录并在总清单添加一行注册。

### 2. 宿主大文件拆分（降低维护成本）

当前 3 个超大文件是后续迭代的最大阻力，按职责渐进拆分（每步保持回归测试通过）：

| 当前巨石文件 | 拆分目标 | 收益 |
|---|---|---|
| `ui/SettingsScreen.kt`（~98 KB） | 拆为 `ProviderSettingsPane`、`AppearanceSettingsPane`、`BackupSettingsPane`、`AdvancedSettingsPane` + **插件声明式设置渲染器**（支持开关/文本/下拉/密钥引用） | 以后新增带配置的能力包，只需声明 `SettingField`，无需修改设置页代码 |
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

- **单文件格式**：UTF-8 Markdown，顶部 YAML frontmatter 包含 `name`（1–64 小写字母/数字/连字符）、`description`（1–1024 UTF-16 单元），可选 `keywords` 与 `attachmentTypes`（不再硬编码在 Kotlin 中）；正文不能为空。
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

### 后续里程碑

- **Slice 2（建立统一能力底座）**：落地 `CapabilityHost`、`PluginContext`、`CapabilityPlugin` 与声明式 `SettingField`；将现有工具、技能、文档解析、路由迁入 `features/*` 能力包，激活 `CapabilityRegistry`。
- **Slice 3（升级 Agent Loop 与柔和插话）**：在 `ChatPipeline` 接入 `PendingSteerQueue`、轮次状态流与每轮检查点；接入 `activate_skill` 两段式按需加载；聊天页支持运行中输入插话。
- **Slice 4（体验打磨与会话产物）**：落地 `ExecutionContext`（自贴链接自动抓网页）与 `ArtifactEntity`（可原地更新的待办清单卡片），完成真机验收。

## 六、不可突破的底线

- 密钥绝不进入插件、`PluginContext`、Prompt、日志或备份。
- 公网请求强制 HTTPS、禁自动重定向，防范内网探测（SSRF）。
- 单库写准入（`Admission`）、恢复互斥、终写不重放、删除先取消等待等既有数据一致性约束不可破坏。
- 插件间不私下互调，依赖方向由 `PackageBoundaryTest` 强制守护。
