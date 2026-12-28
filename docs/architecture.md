# ChatMe 架构、源码索引与写入点清单

> 本文整合原 `architecture.md`、`core-api.md` 与 `core-write-sites.md`，反映当前代码基线。演进方向见 [改造方案](refactor-plan.md)。

单进程，一个生产 `AppDb`。`ChatMeApp` 组装依赖，`MainActivity / Root` 接收界面与系统分享动作。路径相对 [App 源码](../app/src/main/kotlin/app/chatme/)，用 `git ls-files '*ChatScreen.kt'` 定位文件，用 `git grep -n -w planChat -- '*.kt'` 追踪调用者。

```text
:app → :core（纯 JVM 契约、能力声明、策略、本地计算引擎、Skill 解析）
  MainActivity / Root → ChatViewModel → ChatRequests → ChatPipeline → ReplyStore → Room
                                                    ↘ ModelTransport → ProviderAdapter → Api → 模型服务
  documents/DocumentParser（PDF/DOCX/OCR） · skills/SkillManager（SKILL.md） · BuiltInCapabilities → capability/CapabilityHost（工具、技能规格与开关）
```

## 一、目录职责与依赖边界

| 目录 | 放入 | 边界（由 `PackageBoundaryTest` 守护） |
|---|---|---|
| `core/` (`:core`) | 跨层纯规则、能力契约、策略与纯本地计算引擎 | 不依赖 Android、Room、网络或业务实现 |
| `ui/` / `runtime/` | `ui/` 负责 Compose 页面、状态投影、用户命令与首启引导；`runtime/` 负责运行管线与备份/附件/请求协作 | 不直接终写回复，不根据当前页面猜异步结果归属 |
| `domain/` | 与 UI 解耦的纯规划与上下文构建（`ChatPlanning`、`ContextBuilder`） | 不依赖 Compose 或具体 UI 控件 |
| `data/` | Room、事务、写准入、文件、备份恢复、设置与传输适配 | 不反向依赖 UI；`data → net` 仅限白名单 |
| `net/` / `secure/` | 三协议 API、工具协议、受信公网客户端 / 加密凭据 | 不依赖 UI；`net` 不反向依赖 `data` 或 `secure` |
| `capability/` / `features/` | `BuiltInCapabilities.kt` 按序装配 `localtools`、`web`、`skills`；`CapabilityHost` 派生目录、执行索引、技能规格与 `ui/ToolSettingsFields.kt` 消费的窗口开关 | 生产仅根清单引用能力包。插件不互调；网页读取与搜索只注入窄接口，工具句柄按请求创建并随任务结束撤销 |
| `documents/` | PDF / DOCX 解析与离线 OCR 管线 | 仅通过受控接口交付提取文本与页面图 |
| `skills/` | 技能库存储、内置 `SKILL.md` 加载与管理 | 聊天只扩展请求副本，不授予工具权限 |

## 二、按症状快速定位源码

| 要排查或优化的行为 | 源码入口 | 验证要点 |
|---|---|---|
| 聊天顶栏与弹窗 | `ui/chat/ChatScreen.kt`、`ui/chat/ChatTopBar.kt`、`ui/chat/ChatDialogs.kt` | 模型选择、返回/取消、编辑/重生/删除仍指向原消息或运行任务 |
| 输入区、附件条与发送/停止/多模态插话 | `ui/chat/ChatComposer.kt`、`runtime/Picked.kt`、`runtime/ChatAttachments.kt`、`ui/chat/AttachmentPreview.kt` | 焦点、草稿与 `steerInput`/`steerPending` 隔离、运行中“追加/停止”并存与独立插话附件条、`PendingVisionAction.Steer` 视觉确认与跨会话保护 |
| 消息列表、流式跟随、产物卡片与轮次轨迹 | `ui/chat/ChatMessageList.kt` → `ui/chat/MessageBubble.kt`、`ui/chat/MessageMarkdown.kt`、`ui/chat/StepTraceCard.kt`、`ui/chat/ResultCard.kt`、`ui/chat/ChecklistArtifactCard.kt` | 停底与上翻分别测跳动和帧数据；实时 `LiveLoopStatusBar`（四阶段/排队含附件芯片）、`[插话]` 轨迹与可勾选清单卡片原地更新 |
| 会话产物与清单工具 | `core/ArtifactContract.kt`、`core/OutgoingArtifacts.kt`、`data/Artifacts.kt`、`features/localtools/ChecklistTool.kt`、`features/localtools/OutgoingArtifactTools.kt`、`ui/chat/ResultCard.kt`、`ui/chat/ChecklistArtifactCard.kt`、`ui/chat/DraftArtifactCard.kt`、`ui/chat/CalendarEventArtifactCard.kt` | 插件经 `:core` `ArtifactStore` 窄接口写入，零直触 Room/DAO；卡片在 `artifactCards` 注册分派，未知类型与解析失败走降级；保留用户勾选、版本号递增与 64 KiB 限制；`LocalToolsContractTest`、`ChatViewModelTest` |
| 草稿复制/分享与日历事件导出 | `ui/chat/OutgoingArtifactIntents.kt`、`ui/chat/DraftArtifactCard.kt`、`ui/chat/CalendarEventArtifactCard.kt` | **只有用户点击按钮**才构造并启动 Intent（`ACTION_SEND` 走系统选择器、日历用 `ACTION_INSERT`）；工具本身绝不 `startActivity`；`ActivityNotFoundException` / `SecurityException` 只提示不崩溃；不新增权限、不带附件路径或文件 URI；`OutgoingArtifactsTest`、`RestorePageTest` |
| Markdown、代码、公式 | `markdown/MarkdownParser.kt`、`ui/chat/MessageMarkdown.kt`、`ui/chat/CodeBlockCard.kt`、`ui/chat/MathBlock.kt` | `MarkdownParserTest`；深浅色、大字体与 R8 实显 |
| 首启引导、主题、壁纸 | `ui/settings/OnboardingSetup.kt`、`ui/theme/Appearance.kt`、`ui/settings/AppearanceSettingsPane.kt`、`ui/theme/Theme.kt`、`ui/theme/ChatStyleLayer.kt`、`ui/theme/StyleImports.kt` | `TravelsAppearanceTest` + 设备截图 |
| 会话、历史搜索、分支、导出 | `ui/chat/HistoryDrawer.kt` → `ui/Root.kt` → `ui/ChatViewModel.kt` → `runtime/SessionController.kt`、`runtime/SessionQuery.kt`、`runtime/BranchController.kt`；`data/BranchTree.kt`、`ui/chat/ConversationExport.kt` | `ChatViewModelTest`、`BranchTreeTest`、`Phase5BranchIntegrationTest`、`ConversationExportTest` |
| 输入丢失、系统分享、附件 | `MainActivity.kt`、`runtime/ShareIntake.kt`、`ui/Root.kt` → `ChatViewModel.receiveShare` → `runtime/ChatAttachments.kt` 的 `AttachmentController`；`runtime/Picked.kt`、`documents/DocumentParser.kt` | 旋转与切会话不串写；`RestorePageTest`、`DocumentIntegrationTest`、`SharePayloadTest`、`ShareIntegrationTest` |
| 服务商预设、模型列表与路由 | `core/ProviderPresets.kt`、`ui/settings/SettingsScreen.kt`、`ui/settings/ProviderSettingsPane.kt`、`ui/settings/RouteSettingsPane.kt`、`ui/common/ModelPicker.kt`、`data/ProviderSettings.kt`、`Refresh.kt`、`domain/ChatPlanning.kt` | 刷新期间改配置或恢复，旧列表不覆盖新配置；`Phase2DataTest` |
| 提示词、上下文与两段式技能挂载 | `ui/settings/PromptScreen.kt`、`data/Prompts.kt`、`runtime/ChatLogic.kt`、`runtime/SkillSelection.kt`、`skills/SkillManager.kt`、`features/skills/BuiltInSkills.kt`、`core/SkillMatcher.kt` | 首轮直注（手选/MIME）+ 轻量目录；`activate_skill` 经 `SkillActivator` 写入运行期动态 `system` 槽；`ChatLogicTest`、`SkillSelectionTest`、`SkillIntegrationTest` |
| 发送、停止、工具循环、多模态柔和插话与重试 | `runtime/ChatRequests.kt` → `runtime/ChatPipeline.kt` → `runtime/ToolBatchExecutor.kt`、`runtime/SteerCoordinator.kt` → `data/Admission.kt`（`ReplyRun`/`LoopStatus`/`PendingSteerQueue`/`SteerInput`）、`data/ReplyStore.kt`、`data/ToolHistory.kt`、`net/ToolProtocol.kt`、`BuiltInCapabilities.kt` | 单 `ReplyRun`/单 `replyId`；三协议多模态角色严格交替；队列附件纳入 `Admission.pendingPaths()` 防误删；`ChatPipelineTest`、`ChatViewModelTest`、`ApiTest` |
| 联网搜索、网页抓取与上下文风控 | `core/Capability.kt`、`core/WebPolicy.kt`、`features/web/`、`net/PublicWebpage.kt`、`WebSearchClient.kt`、`PublicHttp.kt`、`data/WebSearchSettings.kt`、`ui/settings/AdvancedSettingsPane.kt` | 强制公网 HTTPS、禁重定向；`ExecutionContext` 精确匹配自贴公网 HTTPS URL 自动放行；`web_auto_allow_read_network` 默认关且仅限 `READ_NETWORK`；`WebPolicyTest`、`WebCapabilitiesTest` |
| 备份与恢复冲突 | `runtime/BackupController.kt` → `data/ExportBackup.kt` 的 `applyRestore`、`ui/settings/BackupSettingsPane.kt` | 恢复互斥、含可选 `artifacts` 与 `web_auto_allow_read_network` 白名单、技能合并按冲突选择；预览后本机变更则旧确认被拒；`BackupRecoveryTest`、`RestorePageTest` |

`ChatViewModel` 持有每窗口唯一的 `ChatState` 状态流和输入缓存，`SessionController` 使用同一 `viewModelScope`，管理加载任务、产物实时订阅、恢复后重载和同库窗口间的定向更新，`onCleared` 时注销。切换会话只切换展示，`ReplyRun` 仍归发起窗口；编辑与重生由 `ChatRequests` 规划。

### 模型请求与工具执行核心路径
- **发什么**：`planChat` 生成 `ChatPlan`，`ContextBuilder.outputBudget` 控制预算；续轮计入工具声明、结果、动态技能槽与 `steeredTexts`/`steeredImages` 多模态插话块（图片按 `STEER_IMAGE_TOKENS_ESTIMATE` 估算且不把 base64 写入 `toolTrace`）。
- **何时发**：`ModelTransport.bind(id, ticket)` 返回不含密钥的 `Binding`；`ProviderAdapter` 每轮经 `Binding.admit` 复核原票、服务和模型，取凭据后在锁外联网，配置失效不得改投。
- **怎么编**：`net/Api.kt` 与 `net/ToolProtocol.kt` 处理 OpenAI 兼容、Anthropic、Gemini 三协议与原生联网透传；聊天和 `runtime/HostModelService.kt` 共用此通道。

## 三、持久化写入点清单

新增写入时同步更新下表，并用 `git grep -n -E 'withTransaction|execSQL|openOutputStream|\.delete\(' -- app/src/main` 核查写点。

### 写入前必须确认的三条规则
1. **谁发起**：`Root` 用发起时的 `epoch` 调 `Admission.dispatch`，异步回调继续使用原票 `write(epoch)` 或原运行身份，严禁在回调里重取当前票或当前会话。
2. **谁串行**：`data/Admission.kt` 管理整库准入，`db.admission.writes.withLock` 是整库共享的 `SessionWrites`。多行一致性靠 Room 事务；**等待网络、用户批准、文档解析和任务退出必须在锁外执行**。
3. **何时算完成**：事务提交后才发布状态或释放文件。启动恢复完成前禁止普通写入；备份恢复排斥写者、运行、待写草稿与未决终写。

### 会话与回复写点

| 操作 → 实际写者 | 提交条件与失败处理 | 回归 |
|---|---|---|
| 启动恢复 → `AppDb`、`Recovery.recoverStorage` | 迁移、默认提示、标记中断、删孤儿行，事务后清文件；失败保持关闭，不重放请求 | `MigrationTest`、`Phase2DataTest` |
| 打字、系统分享文本、未消费多模态插话回填 → `SessionController.editDraft` / `unconsumedSteerProjection`；与失败回填共用 `Admission.editing → DraftWrites.saveDraft` | 按库和会话登记待写值，入锁核对象按修订确认。`ReplyRun` 停止/失败/撤销时关闭 `PendingSteerQueue` 并将未消费文本与附件经 `unconsumedSteerProjection` 合并回原会话草稿（已删会话跳过并清理孤儿附件，重启绝不自动重放）。`AttachmentController` 在当前会话正回复、有历史消息或合并后附件超限时经 `SessionController.openBlankDraft` 切新草稿，再用 `editDraft` 合并文本，不打断原 `ReplyRun` | `ChatViewModelTest`、`RestorePageTest`、`SharePayloadTest`、`ShareIntegrationTest` |
| 选文件、运行中插话选件、系统分享附件与移除 → `AttachmentController` → `DraftWrites.saveDraft` / `ReplyRun.retainSteerPaths`、`AttachmentFiles.cleanupUnusedFiles` | 绑定发起会话和恢复代次，复制与 `DocumentParser` 解析全在锁外完成。普通附件保存后递增修订并投影到原会话；运行中插话附件保留在 `ChatState.steerPending` 与 `ReplyRun.activeSteerPaths()` 并纳入 `Admission.pendingPaths()` 防误删；移除或失效后核查全库引用与待写路径再删文件 | `PickedTest`、`DocumentIntegrationTest`、`DocumentParserTest`、`ChatViewModelTest`、`BackupRecoveryTest` |
| 会话产物（清单 / 草稿 / 日历事件）与清单勾选 → `data/Artifacts.kt`（`upsertArtifact` / `upsertChecklistArtifact` / `upsertDraftArtifact` / `upsertCalendarEventArtifact` / `replaceArtifact` / `toggleChecklistArtifactItem`） | 经 `Admission.write(epoch)` 与 `SessionWrites` 串行落盘，校验会话存在、64 KiB `payloadJson` 上限、版本号递增与**同产物 ID 跨类型占用拒绝**，保留用户勾选状态；插件仅通过 `:core` `ArtifactStore` 窄接口按请求绑定调用，请求宿主只从 `data/Artifacts.kt` 的受信工厂取 store，不直调类型专用写入 | `LocalToolsContractTest`、`ChatPipelineTest`、`ChatViewModelTest`、`ExportBackupTest`、`Phase2DataTest` |
| 新建、标题、最近会话 → `SessionController`；提示、选模 → `ChatViewModel`；均经 DAO 写入 | 按原会话定向写；重开在锁外读文件，锁内验代次与引用 | `ChatViewModelTest` |
| 切叶、删子树 → `SessionController → BranchTree.syncActiveBranch`；删会话 → `SessionController.deleteChat → ChatDao` / `ArtifactDao` | `parentId` 与 `currentLeafId` 决定路径。删会话先封 ID，锁外取消并等待运行退出，再入锁事务级联删消息、产物行，清同库窗口缓存和无引用文件 | `ChatViewModelTest`、`Phase5BranchIntegrationTest` |
| 发送、编辑、重生 → `ChatPipeline.startReply → RoomReplyStore.create` | 预检后入锁，经 `Binding.admit` 复核服务、模型、运行和原叶；同事务插助手行并切叶，短不可取消段接管 | `ChatPipelineTest`、`Phase5BranchIntegrationTest` |
| 流式、工具结果、每轮插话与终写 → `RoomReplyStore.checkpoint / finish` | 定时及每轮工具批/插话吸收状态跃迁后串行检查点（`STEP_KIND_STEER` 仅记文本与附件摘要随 `toolTrace` 落盘，单 `replyId`）；子任务退出后按原会话/回复 ID/assistant/streaming 条件更新。终写失败保留 `unsaved` 并阻止新回复，`retrySave` 只重试落盘 | `ChatPipelineTest`、`ChatViewModelTest` |

### 配置、恢复与独立文件写点

| 操作 → 写者 | 必须保持的行为 | 回归 |
|---|---|---|
| 参数、默认项、模型、路由、提示 → `Phase2Settings`、`Prompts` | 按表单原票准入，批量写事务回滚，旧页面不可跨恢复保存 | `RestorePageTest`、`Phase2DataTest` |
| 联网搜索设置与密钥 → `WebSearchSettings / Keys` | 开关、后端、完整公网 HTTPS 地址与 `web_auto_allow_read_network`（默认 `false`）按原票写 `AppSettingEntity` 并触发 `invalidateWeb()`；`providerWrites` 串行化重置与保存，密钥及目标同写加密槽 `web_search:api_key` / `:target`，不导出；有密钥时恢复拒绝换目标 | `WebPolicyTest`、`Phase2DataTest`、`WebCapabilitiesTest`、`PackageBoundaryTest` |
| 服务与密钥 → `ProviderSettings / Keys`；拉列表 → `Refresh` | 写准入后取服务锁；变更使旧绑定失效，库失败补偿密钥；仅无有效默认模型时同事务写入推荐默认 `ChatDefaults` | `Phase2DataTest`、`Phase4IntegrationTest` |
| 技能独立试用 → `HostModelService.trial`（无持久化写点） | 发前与返回时复核来源、恢复票与模型绑定，只返回正文和用量摘要，不写会话或用量 | `SkillIntegrationTest` |
| 长任务进度通知 → `ReplyRunService`（无持久化写点） | 只观察 `db.admission.active` / `ReplyRun.loopStatus` / `admission.approval`；零写点、零密钥、零会话锁，不接管也不取消 `ReplyRun`；运行释放、身份变化、移除任务或系统超时时 `stopForeground` + `stopSelf`；通知只显示阶段/轮次/步数，不含正文、密钥或路径；`VISIBILITY_PRIVATE` + `FLAG_IMMUTABLE` | `ReplyRunServiceTest`、`PackageBoundaryTest` |
| v2 备份恢复 → `BackupController` → `ExportBackup.applyRestore` | 事务复核快照、附件和 streaming；Room 提交后立即推进代次并重读。技能合并失败报告部分成功，重试只合并技能并复核同名快照 | `BackupRecoveryTest`、`RestorePageTest`、`ChatViewModelTest` |
| 技能库 → `SkillManager.change / setBuiltInEnabled` | 用户原文与启用值写 `catalog`，内置停用名写 `builtin-disabled.txt`；串行原子替换后发布。升级重名保留用户原文，改名前暂停挂载 | `SkillManagerTest`、`SkillIntegrationTest` |
| 外观与外部导出 → `Appearance / StyleImports / DocumentWriter / AttachmentPreview` | 独立于聊天恢复事务，导出复核来源与目标，失败单独反馈 | `TravelsAppearanceTest`、`Phase4IntegrationTest` |

## 四、审查改动自检清单

- 画出从用户动作到落盘或联网的路径：切会话、恢复备份、取消后，旧回调在哪里被拒绝？
- 检查持锁区间：网络、工具确认、文档解析、等待任务退出是否全在会话锁外？
- 检查密钥边界：密钥是否只出现在 `Keys` 与受信传输层，未进入插件、Prompt、日志或备份？
- 运行 `PackageBoundaryTest` 并按 [开发与验证指南](development-guide.md) 跑齐对应回归测试。
