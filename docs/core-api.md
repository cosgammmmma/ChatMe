# 从功能找到代码

下表路径相对 [App 源码](../app/src/main/kotlin/app/chatme/)。用 `git ls-files '*ChatScreen.kt' '*ChatViewModelTest.kt'` 定位文件，用 `git grep -n -w planChat -- '*.kt'` 追踪调用者。测试命令见[验证矩阵](development-guide.md#验证矩阵)。

## 按症状定位

| 要优化的行为 | 先看这里 | 如何判断改对了 |
|---|---|---|
| 流式跟随、滚动卡顿 | `ui/ChatScreen.kt` 的 `LazyColumn`、`scrollToItem` → `MessageBubble.kt`、`MessageContent.kt` | 同一长对话，分别测停在底部和上翻阅读；正文、推理、公式增高时记录跳动和[帧数据](development-guide.md#性能对照) |
| Markdown、代码、公式 | `ui/MarkdownParser.kt` 管解析，`MessageContent.kt` 管展示 | `MarkdownParserTest` 固定输入；深浅色、字体放大和 R8 下检查实际绘制 |
| 主题、壁纸、字体 | `ui/Appearance.kt`、`Theme.kt`、`ChatStyleLayer.kt`；导入看 `StyleImports.kt` | 切回自定义后偏好保留；`TravelsAppearanceTest` + 设备截图 |
| 历史、分支、导出 | `ui/HistoryDrawer.kt`、`data/BranchTree.kt`、`ui/ConversationExport.kt` | 搜索能找到旁支，切叶后重开一致，导出只含当前根到叶。`BranchTreeTest`、`Phase5BranchIntegrationTest` |
| 输入丢失、附件迟到 | `ui/ChatScreen.kt` 的 `imageSession` / `fileSession` → `Root.onAttach` → `ChatAttachments.kt`；解析看 `Picked.kt`、`DocumentParser.kt` | 同一文件做旋转对照，切会话再返回不能串写。`RestorePageTest`、`DocumentIntegrationTest` |
| 服务、模型列表和路由 | `ui/SettingsScreen.kt`、`ModelPicker.kt` → `data/ProviderSettings.kt`、`Refresh.kt`、`Phase2Settings.kt` | 刷新期间改配置或恢复备份，旧列表不能覆盖新配置。`Phase2DataTest` |
| 提示词和上下文 | `ui/PromptScreen.kt`、`data/Prompts.kt` → `ui/ChatLogic.kt` 的 `planChat` | 固定两条分支、不同提示和模型能力，比较实际入选消息、图片和预算。`ChatLogicTest` |
| [技能中心](skill-center.md) | `SkillFormat` → `skills/SkillManager` → `ui/SkillCenter.kt`；聊天看 `SkillPicker`、`SkillSelection`、`planChat`，试用看 `SkillTrial`、`HostModelService` | 只扩展请求副本并计入预算，创建和每轮发送前复核。`SkillSelectionTest`、`SkillIntegrationTest` |
| 备份与冲突 | `data/ExportBackup.kt` 的 `applyRestore` → [恢复写点](core-write-sites.md) | 预览后再修改本机，旧确认被拒；故障回滚。`BackupRecoveryTest`、`RestorePageTest` |

### 新增会话级设置

**只在这次打开有效**：仿 `ChatState.enabledTools` 和 `ChatViewModel.toggleTool`，定义初始值和切换时机。**重开仍有效**：用 `git grep -n systemPrompt -- '*.kt'` 对照以下链路。

1. 定义新建、继承、清空、重开和发请求时的值。仿 `Root.onUpdateSystemPrompt → ChatViewModel.updateSystemPrompt → normalizeSystemPrompt`，入口校验一次。
2. 捕获 `sessionKey`，按[会话写入规则](core-write-sites.md)定向更新 `Daos.kt`，通过 `project(session)` 同步窗口。检查快速会话尚无行时的 `ChatState.draftWrite`、首发建行和命名新建，避免整行覆盖草稿。
3. 持久化字段同步 `ConversationEntity`、`AppDb` 迁移、[Room schema](../app/schemas/app.chatme.data.AppDb/)和备份编解码、缺字段与合并语义。参与请求时同步 `ChatRequests`、`planChat`。
4. 验证首发前设置、切换、重开、恢复前旧回调和请求实际值。参考 `Phase2SettingsTest`、`ChatViewModelTest.systemPromptPrioritySendsConversationOverGlobalOverDefault`，叠加迁移与备份用例。

## 回复运行

| 故障位置 | 对应入口与判定 |
|---|---|
| 点发送后内容不对 | [ChatRequests](../app/src/main/kotlin/app/chatme/ui/ChatRequests.kt) 固定会话、叶、修订、工具集合和恢复代次。认领后准备 `PreparedReply`。预检失败不消费输入 |
| 切会话、停止或重试异常 | [ChatPipeline](../app/src/main/kotlin/app/chatme/ui/ChatPipeline.kt) 的 `startReply` 由发起 VM 创建 `ReplyRun`，每库一个。建行并接管后才发布和联网。切会话不停；`stop(expected)` 只停原运行，原 VM 清除会取消 |
| 中断、重复回复或保存失败 | `streamReply` 聚合正文、推理、用量和工具；[ReplyStore](../app/src/main/kotlin/app/chatme/data/ReplyStore.kt) 负责 `create/checkpoint/finish/saveDraft`。`retrySave` 只重试原终写。用 `ChatPipelineTest` 的 `MemoryStore` 注入失败，再用 `ChatViewModelTest` 验证真实库 |

## 模型请求怎么改

- **发什么**：`planChat` 产生 `ChatPlan`，`roundBudget` 复用 `ContextBuilder.outputBudget`。续轮计入工具声明和结果；估算不当实耗，`includingRound` 缺项仍未知。
- **何时发送**：[ModelTransport](../app/src/main/kotlin/app/chatme/data/ModelTransport.kt) 的 `bind(id, ticket)` 返回不含密钥的 `Binding`。`ProviderAdapter` 每轮经 `Binding.admit` 复核原票、服务和模型，取当前凭据后入队。等待网络时释放锁；取消传到底层，已发请求不能保证撤回。配置失效不得改投。
- **怎样编码**：`net/Api.kt` 管鉴权、请求和流；`ToolProtocol.kt` 管声明、分片、关联和回填。公网 HTTPS，保留本机和局域网例外，禁自动重定向。新供应商还要测列表、能力映射、设置和凭据。
- **谁共用**：聊天和 [HostModelService](../app/src/main/kotlin/app/chatme/ui/HostModelService.kt) 都走此端口。模板只发一条已确认的 user 文本，不附历史、工具、系统提示或附件。正文和推理合计 ≤32768 UTF-16 单元。同预览重试取消旧调用。改传输必须覆盖两条路径。

## 扩展边界

| 作者要做什么 | 宿主实现 | 验证入口 |
|---|---|---|
| [增加本地工具](internal-plugin-guide.md) | `ToolRegistry.select → parse → ToolCall.execute`；`data/ToolHistory.kt` 只保存静态结果 | `ApiTest`、`UnitConverterTest`、`Phase4IntegrationTest` |
| [写 JSON 模板](plugin-api-v1.md) | [解析](../core/src/main/kotlin/app/chatme/core/PluginApiV1.kt) → [快照与命令](../core/src/main/kotlin/app/chatme/core/Extensions.kt) → [渲染](../core/src/main/kotlin/app/chatme/core/TemplateRenderer.kt) | `PluginApiV1Test`、`ExtensionsTest` |
| 改管理页 | `ui/PluginScreen.kt → PluginManager → PluginRegistry / PluginStore`，界面观察 `ExtensionHost.active` | `PluginManagerTest`、`PluginRecoveryTest` |
| 改预览、追加或导出 | `ui/ExtensionActions.kt` 绑定来源，`ActionRequest.render` 生成预览。`insertPreview` 追加最新草稿，`PendingExport.take` 一次取走成品；来源或注册表变化后重新预览 | `ExtensionActionsTest`、`ChatViewModelTest` |
