# Core 1.0 能力索引

按要改的行为找入口，再读对应函数和末列测试。路径相对 [app/chatme](../app/src/main/kotlin/app/chatme/)，测试按类名在 [JVM](../app/src/test/kotlin/app/chatme/) 或[设备](../app/src/androidTest/kotlin/app/chatme/) 定位。`*.kt` 也可能仅含顶层函数。这里描述仓库内部协作，不承诺 `internal` 二进制 API。

- **扩展**：受信工具作者直接构造定义、准备和执行闭包；外部作者只写 [JSON v1](plugin-api-v1.md)。
- **宿主**：页面提交操作，VM 协调窗口和投影；设置页已有独立 CRUD，不是插件服务。
- **基础设施**：只有改变共享规则、实现端口或修复一致性时才动。核对[写入点](core-write-sites.md)时从最新章节向下读，同一落点以新记录为准。

## 会话、草稿与文件

| 层级与位置 | 调用者、输入 → 效果 | 生命周期、失败与对照测试 |
|---|---|---|
| 基础设施 `data/Admission.kt` · `Admission` | `ChatMeApp` 配合 `data/Recovery.kt` 的 `recoverStorage` 开放普通写。`Root` 用发起时的 epoch 调 `dispatch` 登记同步交接；异步写用 `write(epoch)`，旧票不能换新票。`claim/release` 按 `ReplyRun` 身份操作同库唯一 active。 | `dispatch` 过期不执行，`write` 拒绝旧票。`restore` 排斥写者、运行、unsaved 和脏草稿，成功才递增恢复及密钥代次。`RestorePageTest`、`ChatViewModelTest`。 |
| 基础设施 同文件 `SessionWrites` | VM、附件和管线共用 `db.admission.writes.withLock`，在写登记内用一把 Mutex 串行会话命令，返回块结果。 | 不是每会话或每窗口一把锁，也不替代事务、原票或目标复核。删除封 ID 后在锁外取消并 join，再入锁提交；失败解除封锁。`ChatViewModelTest`。 |
| 宿主 `ui/ChatViewModel.kt` → `data/DraftWrites.kt` · `AppDb.saveDraft` | `editDraft` → `Admission.editing` 按会话登记 `PendingDraft`；`persistInput` 入锁比对行对象。事务可首次创建快速会话、写文本；`files=null` 不替换附件行，空列表表示清空。 | `AppDb.draftWrites` 仅跑有限本地保存，库关闭取消；不随窗口清除而转移或丢弃待写值。匹配修订才确认，失败保留并阻止恢复；内存不抗强杀。`ChatViewModelTest`、`RestorePageTest`。 |
| 基础设施 `data/AttachmentFiles.kt` | `ui/Picked.kt`、`ui/DocumentParser.kt`、`ui/ChatAttachments.kt` 用 `newPickedFile/copyLimited` 等管理私有文件；`readingFiles` 在读取期间保留路径。`ChatState.draftWrite` 将原件和派生页映射成附件行。 | 导入绑定发起会话与代次；取消时创建者清未交接文件。提交删除后 `cleanupUnusedFiles` 核对全库路径、pending、额外保留和读者；禁止按单条消息直接删文件。`PickedTest`、`DocumentIntegrationTest`、`Phase5BranchIntegrationTest`。 |
| 宿主 `data/BranchTree.kt`、`ui/ConversationExport.kt` | VM 按 `parentId` 与 `currentLeafId` 解析同会话路径，切叶或删子树时事务内 `syncActiveBranch`。导出取当时根到叶，不取历史搜索全集。 | 保留旁支，异步返回不能改写后来选中的会话。`BranchTreeTest`、`ConversationExportTest`、`Phase5BranchIntegrationTest`。 |
| 基础设施 `data/ExportBackup.kt` | 设置页经 VM 确认冲突，`applyRestore` 接收预览和选择 → `BackupSummary`。v2 合并选中会话全部分支和全局配置，不从备份替换本机草稿、附件原件、密钥、外观或插件目录。 | 确认前可放弃；提交段不可取消，排他事务复查代次、本机快照、附件和 streaming，失败回滚，成功重读。不能用删库解决旧格式。`BackupRecoveryTest`、`RestorePageTest`。 |

### 新增会话级设置

先判定重开是否保留。只在本次打开有效的开关看 `ui/ChatLogic.kt` 的 `ChatState.enabledTools` 与 `ChatViewModel.toggleTool`；要随对话保存的值，沿 `systemPrompt` 查全链：

1. 明确新建默认、继承、清空、重开、是否进入请求与备份。`ui/Root.kt` 的 `onUpdateSystemPrompt` → `ChatViewModel.updateSystemPrompt` → `data/Phase2Settings.kt` 的 `normalizeSystemPrompt` 是入口校验和投影范例；别把会话值写到全局设置。
2. 捕获 `sessionKey`，锁内按原会话定向更新 `data/Daos.kt`，`project(session)` 同步窗口。快速会话可能尚无行，检查 `ChatState.draftWrite`、首发建行、命名新建和重新加载；不要整行覆盖并发草稿。
3. 持久字段查 `data/Entities.kt` 的 `ConversationEntity`、`data/AppDb.kt` 迁移及 [Room schema](../app/schemas/app.chatme.data.AppDb/)。检查 `ExportBackup.kt` 编解码、冲突合并及缺字段语义；影响模型时再查 `ChatRequests` 和 `planChat`。同步写点。
4. 参照 `Phase2SettingsTest`、`ChatLogicTest`、`ChatViewModelTest.systemPromptPrioritySendsConversationOverGlobalOverDefault`；补首发前设置、切换、重开和跨恢复旧回调。按[矩阵](development-guide.md#验证矩阵)叠加迁移、备份和请求测试。

## 回复运行

`ui/ChatViewModel.kt` → `ui/ChatRequests.kt` → `ui/ChatPipeline.kt` → `data/ReplyStore.kt`。页面、模板和工具都没有回复写权。

| 层级与能力 | 谁交给谁、何时可见 | 取消与约束；测试 |
|---|---|---|
| 宿主 `ChatRequests` | VM 调 `send/editMessage/regenerate`。固定点击时的会话、叶、输入、工具集和代次，把准备闭包交给管线。认领后解析模型、路由、Prompt、路径、文件 → `PreparedReply`（绑定、计划、锁内创建变更、提交后发布）。 | 预检失败不消费草稿。发送新增问题并转交附件；编辑复制引用建同级问题；重生只给原问题加同级回复。`ChatLogicTest`、`Phase5BranchIntegrationTest`。 |
| 基础设施 `ChatPipeline` | `startReply` 用发起 VM 作用域创建 `ReplyRun(session, leaf, job)`，`replyId` 兼运行 ID。先认领，再准备，建行与接管在短不可取消段完成，发布后才联网。`streamReply` 聚合正文、推理、用量与工具，定时及工具后写检查点。 | 切会话不停；`stop(expected)` 只停原运行，发起 VM 清除取消。等待子任务退出后 `finalizeReply` 终写。失败保留 `unsaved`，即使运行释放仍挡新生成；`retrySave` 核对原对象只重试落盘。`ChatPipelineTest`、`ChatViewModelTest`。 |
| 基础设施 `ReplyStore` 接口 | 管线注入同库 `admission` 和四个挂起操作：`create` 接运行、绑定、模型、`ReplyCreation`、可空草稿修订；`checkpoint/finish` 接助手行；`saveDraft` 接失败回填值。成功返回 Unit，失败向上传播。 | 存储不决定重发或启动任务。普通发送已建行后请求失败才尝试按未变修订回填。替身见 `ChatPipelineTest` 的 `MemoryStore`。 |
| 基础设施 `RoomReplyStore` | `create` 在 `Binding.admit` 事务内复核活性、原叶、发送修订与待写文本，消费草稿、移交引用、切叶、插行。`saveDraft` 委托同库实现。 | 检查点和终写按会话、回复 ID、assistant、streaming 条件命中一行；不得补建，生产 `upsertMessage` 仅恢复用。进程中断按最后检查点显示中断。`ChatViewModelTest`、`Phase2DataTest`。 |

## 模型请求怎么改

先区分**发什么**、**何时允许发**和**线上如何编码**。跨来源改动同时验证聊天和模板 AI。

| 位置 | 输入 → 输出、调用者 | 不能绕过的边界；测试 |
|---|---|---|
| 宿主 `ui/ChatLogic.kt` | `ChatRequests` 调顶层 `planChat`，把选中路径、图片、Prompt、档位、参数与所选工具变成 `ChatPlan`；`roundBudget` 复用 `ui/HostModelService.kt` 的 `ContextBuilder.outputBudget`。 | 纯规划，不写库。只发入选历史；核对视觉能力，续轮计入声明和回填，估算不等于实际用量。`ChatLogicTest`、`Phase4IntegrationTest`。 |
| 基础设施 `data/ModelTransport.kt` · `ModelTransport` | 管线和模板宿主共用。`bind(id,ticket)` → `Binding`；`checkCurrent` 复核；`stream` 接绑定、模型、turns、档位、选项与回调，返回单轮正文，增量、用量和工具调用另走回调。 | 调用协程拥有取消，端口不存历史、不自动改投。`includingRound` 缺项仍未知。替身见 `ChatPipelineTest`。 |
| 基础设施 同文件 `ProviderAdapter` | 实现上述端口。`data/ProviderSettings.kt` 的 `providerBinding` 预检凭据，绑定只留服务行、代次与票。每轮 `Binding.admit` 按原票写登记 → 服务锁 → Room 事务复查服务和模型，取当前密钥、`beforeSend`、入队。 | 等网络在锁外，取消传到底层，已发不可保证撤回。配置、密钥或恢复使旧绑定失效；列表刷新另查 `data/Refresh.kt`。`Phase2DataTest`、`Phase4IntegrationTest`。 |
| 基础设施 `net/Api.kt`、`net/ToolProtocol.kt` | `Api.streamChat` 处理请求、鉴权与流；工具声明、分片、调用关联、回填及估算在协议文件。新供应商还需核对列表、服务配置、设置 UI 与能力映射。 | 保留公网 HTTPS、本机/局域网例外、禁重定向和取消。不能按具体工具名分支。`ApiTest`、`ProviderInputTest`、`Phase4IntegrationTest`。 |
| 宿主 `ui/HostModelService.kt` | `ui/ExtensionDialogs.kt` 另选 `ModelChoice` 并确认；`invoke` 接 `ActionPreview`、选择、活动状态 → `ModelResult`。只发确认文本一条 user（UTF-8 ≤16 KiB），输出预算至多 2048 Token，正文与推理合计 ≤32768 UTF-16 单元。 | 不附历史、工具、提示或附件。同预览重试取消旧调用，来源失效取消；有效非空结果才写 `last_plugin_usage`，追加草稿另验。`Phase4IntegrationTest`、`ChatViewModelTest.pluginPreviewAndLateUsageCannotCrossRestore`。 |

## 扩展边界

模板解析查 [PluginApiV1.kt](../core/src/main/kotlin/app/chatme/core/PluginApiV1.kt)，命令与快照查 [Extensions.kt](../core/src/main/kotlin/app/chatme/core/Extensions.kt)，渲染限制查 [TemplateRenderer.kt](../core/src/main/kotlin/app/chatme/core/TemplateRenderer.kt)。宿主 `ActionRequest.render` 生成预览，`ChatViewModel.insertPreview` 追加最新草稿；导出用 `PendingExport.take` 一次取走成品，插件结果须仍属于原来源。

| 位置与层级 | 输入、返回、所有者和失效 | 参考 |
|---|---|---|
| 扩展 `net/Tools.kt` · `LocalTool` | 作者交 `ToolDefinition` 和纯 `prepare(Json.Obj)`，校验后返回 `PreparedTool`，不得提前执行。实例 `revoke()` 后失效，不复活原许可。 | `net/BuiltInTools.kt`、`ApiTest` |
| 扩展 同文件 `PreparedTool` | 作者提供 `preview` 和 `suspend () -> String`；只持已验证值，由宿主单次审批后执行，协作取消，无外部副作用。 | `TextToolFixture`、`Phase4IntegrationTest` |
| 宿主 同文件 `ToolRegistry` | 组装 `LocalTool` 列表，按稳定 ID `select` 本次集合，协议按调用 ID、名称与参数 `parse` → `ToolCall`。管线监听撤销、等待批准、执行、回填；工具不能自行授权。 | [开发示例和限额](internal-plugin-guide.md)、`ChatLogicTest` |
| 基础设施 `data/ToolHistory.kt` | 管线将 `ToolRecord` 列表 `traceJson()` 写入原助手行；`history()`、`toolLabels()`、`readTrace` 只校验/展示数据，无任务或运行时依赖。 | `BackupIntegrityTest.unregisteredTextToolRoundTripsWithoutArguments`、`Phase4IntegrationTest` |
| 宿主 `ExtensionHost.kt` | UI 观察 `active`，即 `PluginManager.state`，从 `PluginState.registry` 取冻结命令表。`ui/ExtensionActions.kt` 绑定来源，`commands.message/export` 只读文本快照 → 候选文本。 | 换表使旧预览失效，追加或写 URI 前复核；`ExtensionActionsTest`、`PluginManagerTest`。 |
| 基础设施 `plugins/PluginManager.kt` | 启动调 `start`；`ui/PluginScreen.kt` 走 `install/setEnabled/uninstall/setSafeMode` 等。`PluginRegistry.kt` 建候选，`PluginStore.kt` 按 ID 落盘，宿主 `commit` 发布。 | IO 串行不可取消，未就绪和保存中无命令，变更写失败还原前一快照，不重启已取消工作。安全模式保留开关，`disableAll` 只管模板。`PluginManagerTest`、`PluginRecoveryTest`。 |
