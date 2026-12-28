# ChatMe 架构解耦与演进计划（Slice 5）

> **当前基线**：`chatme_core` / `v3.1.0`（`70b2da5`，Room v14）之上已完成 Slice 5 的 S5.1～S5.14（目标 `v3.2.0`，Room v14 不变、零迁移）；S5.15 与发布收尾进行中。
> **历史归档**：已完成的 Slice 1～4 改造设计与验收记录已移至 [history/slice-1-to-4-archive.md](history/slice-1-to-4-archive.md)。

本计划围绕四条明确决策制定：

1. **目标人群收敛**：**能够拿到大模型 API Key 的普通人，对协议、端点、模型参数、路由等一概不了解。**（详见 [产品纲领](product-charter.md)）
2. **先拆 UI，解耦成可复用小碎片**：把 59 文件 / 14,452 行的平铺 `ui/` 拆清职责——非 Compose 编排层抽离、大 UI 文件按组件拆碎、按功能域分包、切断 `ui -> ChatMeApp` 双向环。
3. **全项目依赖疏通与解耦**：把错位契约归位、对齐 `PackageBoundaryTest` 守卫规则、消除双向环与硬编码白名单，让整个项目形成清晰单向 DAG。
4. **验收口径**：物理真机统一由 **Android 模拟器（AVD，API 37 及可选 API 26）** 验收替代，每次改动均保持**功能零损失、行为等价、测试全绿**。

## 一、三大执行原则

- **纯重构与新功能严格分离**：Slice 5A～5C 全程保持行为 100% 等价、零数据库迁移、零备份格式变化，不借重构偷改业务逻辑。
- **先加固守卫，再搬文件**：`PackageBoundaryTest` 目前含硬编码文件名白名单（如 `"ExportBackup"`、`"ChatPipeline"`、`"SessionController"`、`"Tools"`），拆包改名前先补齐或同步守卫，严禁编译绿了却静默绕过架构边界。
- **小步原子提交 + 独立验收**：每完成一个切片必跑 `--rerun` 校验并本地 `git commit`（不自动 `git push`）；每个阶段（5A / 5B / 5C / 5D）收尾单开干净上下文子 Agent 独立验收。

## 二、目标依赖拓扑（单向 DAG）

```text
app.chatme (装配根: ChatMeApp / MainActivity / BuiltInCapabilities)
  ├─→ ui/* (chat / settings / skills / theme / common / markdown — 仅消费窄接口与状态投影)
  ├─→ runtime/* (会话、管线、附件、备份、技能编排 — 不含 Compose 控件)
  ├─→ capability (CapabilityHost / CapabilityPlugin / ToolContract / ToolRegistry)
  └─→ features/* (localtools / web / skills — 互不互调，不直连 data/secure/ui)
        ├─→ capability
        └─→ :core (纯 JVM 零第三方运行时依赖)
runtime/* ─→ capability, domain, data, documents, skills, net, :core
domain/*  ─→ :core (逐步脱离 Room Entity 直引)
data/*    ─→ secure, net(白名单), :core
net/*     ─→ capability(仅 ToolRegistry/ToolCall/ToolResult), :core
```

**核心变化**：
- 切断 `app.chatme.ui <-> app.chatme` 双向环（9 个 UI 文件不再直引 `ChatMeApp`）。
- 切断 `features/* -> net` 假依赖（仅 `web` 保留 `WebSearchRunner` 窄契约）。
- 激活真正的 `runtime/` 编排层，把 4,629 行非 Compose 业务逻辑从 `ui/` 移出。
- `MarkdownParser.kt` 因强依赖 `org.commonmark` 与 `dev.snipme.highlights`，**不进 `:core`**，独立为 `:app` 内 `app.chatme.markdown` 包。

## 三、分阶段切片路线（Slice 5）

### 阶段 5A · 破环、契约归位与守卫加固（前置地基）

- [x] **S5.1 工具契约迁出 `net/`**：将 `ToolDefinition`、`PreparedTool`、`LocalTool`、`ToolRegistry`、`ToolCall`、`ToolResult` 从 `net/Tools.kt`（202 行）迁至 `capability/`，切断 `features/localtools`、`features/skills` 对 `net` 的假依赖；确认形成单向 `net -> capability` 无环。
- [x] **S5.2 切断 `ui -> ChatMeApp` 双向环**：盘点 9 个直引 `ChatMeApp` 的 UI 文件（`AdvancedSettingsPane`、`BackupSettingsPane`、`ChatViewModel`、`ModelPicker`、`OnboardingSetup`、`ProviderSettingsPane`、`Root`、`RouteSettingsPane`、`SettingsScreen`），抽象窄依赖容器/回调接口注入，使 `ui/` 彻底摆脱根包引用。
- [x] **S5.3 合并冗余清单工具 + 加固 `PackageBoundaryTest`**：评估收口语义重叠的 `organize_checklist` 至 `upsert_checklist`（保持历史轨迹可读、不丢功能）；将 `PackageBoundaryTest` 中的硬编码文件名白名单逐步对齐到包/契约级规则，为 5B/5C 拆包铺路。
- **阶段验收点 A**：`PackageBoundaryTest` + `:core:test` + `:app:testDebugUnitTest` 全过；独立子 Agent 复核无新环、无行为变化。

### 阶段 5B · 先把 `ui/` 拆解成可复用小碎片（核心主战）

1. **先剥离非 UI 逻辑（清淤 `ui/`）**
   - [x] **S5.4 `MarkdownParser` 独立成包**：将 `ui/MarkdownParser.kt`（685 行）迁至 `app.chatme.markdown` 并按块解析/行内数学/代码高亮拆为 3 个小文件（不进 `:core`）。
   - [x] **S5.5 编排逻辑迁入 `runtime/`**：先对齐 `PackageBoundaryTest` 中 `runtime` 边界定义（允许编排层经明确端口依赖 `data`/`net`/`documents`/`skills`），再将 `ChatPipeline`（641 行）、`ChatRequests`（494 行）、`ChatLogic`（351 行）、`SkillSelection`（323 行）、`HostModelService`（82 行）、`BackupController`（66 行）、`ConversationTitle`（12 行）迁入 `runtime/`。
   - [x] **S5.6 会话与输入适配迁入 `runtime/`**：将 `SessionController`（615 行）、`ChatAttachments`（406 行）、`Picked`（140 行）、`AttachmentContent`（89 行）、`ShareIntake`（59 行）、`DocumentDraft`（40 行）、`DocumentWriter`（21 行）迁入 `runtime/`，`ui/` 仅留 `ChatViewModel` 与纯 Compose 界面。
2. **再把 Compose 大文件拆成小碎片并分域**
   - [x] **S5.7 拆分聊天与渲染大文件**：
     - `MessageContent.kt`（630 行）→ 拆为 `MessageMarkdown`、`CodeBlockCard`、`MathBlock`、`ReasoningCard` 等独立小组件。
     - `ChatComposer.kt`（460 行）→ 拆为 `ComposerInputBar`、`PendingAttachmentStrip`、`SteerModeControls`。
     - `StepTraceCard.kt`（349 行）→ 拆为 `LiveLoopStatusBar` 与 `StepTraceList`。
   - [x] **S5.8 拆分设置页大文件**：
     - `ProviderSettingsPane.kt`（583 行）→ 拆为服务商列表、密钥/端点表单、`ModelEditDialog`。
     - `RouteSettingsPane.kt`（504 行）→ 拆为 `RouteCaseEditorCard`、`NewChatDefaults`。
     - `AdvancedSettingsPane.kt`（470 行）→ 拆为生成参数卡片、联网配置卡片、工具与技能入口。
   - [x] **S5.9 `ui/` 按功能域分包 + 公共小组件沉淀**：将剩余 Compose 文件整理为 `ui/chat/`、`ui/settings/`、`ui/skills/`、`ui/theme/`、`ui/common/`，提取重复按钮、卡片、弹窗外壳到 `ui/common/`；确保新文件职责单一（目标 100～250 行）。
- **阶段验收点 B**：全量 JVM + Debug/AndroidTest APK + 模拟器全量插桩（含 `TravelsAppearanceTest`、`RestorePageTest`、`Phase4IntegrationTest`）+ Release R8/Lint 零错误；独立子 Agent 复核无巨型文件、无功能损失。

### 阶段 5C · 全项目依赖疏通与核心模块解耦

- [x] **S5.10 疏通 `domain/` 与 `runtime/` 内部依赖**：拆分 `ChatPipeline`（抽离 `ToolBatchExecutor`、`SteerCoordinator`）和 `SessionController`（抽离 `BranchController`、`SessionQuery`）；评估将 `ChatPlanning` / `ContextBuilder` 所需的模型参数提炼为纯值对象，减少 `domain -> data` Room 实体耦合。（注：纯值对象提炼已评估，`domain -> data` 未被边界守卫禁止、本次未做，`ContextBuilder` 仍直接读 `ModelEntity`。）
- [x] **S5.11 重构 `ContextBuilder` 防爆窗**：将当前 16 行粗略估算升级为可测的预算治理器（旧工具结果摘要折叠 + 长对话渐进裁剪），解决多模态柔和插话叠加长文档易超窗报错的问题。
- [x] **S5.12 按痛点拆分其余大文件与扩展点**：
  - 仅在需要隔离单测/依赖时，按引擎拆分 `documents/DocumentParser.kt`（724 行：`DocumentProbe`、`PdfParser`、`DocxParser`、`OcrEngine`）。（未做：当前没有需要隔离单测或依赖的痛点，按"仅在需要时"的口径跳过。）
  - 保留 `net/Api.kt`（718 行）和 `data/ExportBackup.kt`（769 行）的高内聚 `private` 共享结构；若拆分须严格控制在无无谓 `internal` 泄漏的边界内（如 `ConversationExport.kt` 独立导出逻辑）。
  - 为新增第 2 种产物卡片预留简洁的 `ResultCard` 注册分派与 `CapabilityPlugin` 通用请求绑定（避免随能力增长线性改宿主）。（已做，并已用草稿与日历事件两种产物验证：新增产物只需注册绑定与卡片，不再改宿主分派。）
- **阶段验收点 C**：全量 JVM + `PackageBoundaryTest` + 依赖图复扫（确认零双向环、`ui -> data` import 断崖式下降）；独立子 Agent 复核。

### 阶段 5D · 产品闭环补齐与模拟器验收（v3.2 目标）

- [x] **S5.13 补齐标杆闭环产物**：新增「草稿卡片」（一键复制 / 系统分享发出，绝不擅自发送）与免重权限的「日历事件 Intent 导出」。
- [x] **S5.14 手机中断体验完善**：接入可选的 `ForegroundService` + 进度通知，让长耗时多轮任务在切后台/锁屏时可继续运行并一键返回当前轮次。
- [x] **S5.15 模拟器全量与 Release 验收**：按 [开发与验证指南](development-guide.md) 在 API 37 模拟器（及可用的 API 26 AVD）完成全量插桩、冷启动基准与 R8/Lint 验收；冻结新增皮肤/壁纸/自定义气泡等外观扩张。（已完成全量插桩 186 项、Release R8 构建与 Lint 0 错误；冷启动基准与 API 26 AVD 未测，见发布说明。）

## 四、不可突破的底线

- `:app -> :core`，`:core` 保持纯 JVM 零第三方运行时依赖。
- 单进程 `AppDb` + `Admission` + `SessionWrites`；等待网络、用户确认、文档解析与任务退出必须在会话锁外执行。
- 密钥仅限 `Keys` 与受信传输层，绝不进入插件、Prompt、日志或备份。
- 公网抓取与搜索强制 HTTPS、全 DNS 校验、禁自动重定向防 SSRF。
- 插件间禁止私下互调，依赖边界由 `PackageBoundaryTest` 强制守护。
- 功能零损失：所有现有聊天、分支、分享、OCR、技能、联网、清单卡片、柔和插话与 v2 备份恢复能力必须完整保留并通过回归。
