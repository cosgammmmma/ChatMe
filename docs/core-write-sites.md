# Core 1.0 · 写入点清单

## Session 12 · 2F-2（替代下方历史运行写点）

| 入口及实际写者 | 顺序与失败处理 |
|---|---|
| `ChatRequests` 三入口 → `ChatPipeline.startReply` → `RoomReplyStore.create` | 按库认领 → 读者保护、规划和文件预检 → SessionWrites → 原票写准入、服务锁、Room 事务。复核服务、完整模型、任务、原叶；普通发送另核对待写文本与修订，建会话/标题、消费草稿及附件，编辑仅复制引用，重生不新增问题；同事务切叶并插入助手。不可取消段接管已提交行，按修订确认草稿再发布。 |
| `ChatPipeline.streamReply/finalizeReply/retrySave` → `RoomReplyStore.checkpoint/finish` | 检查点串行，定时及工具完成后写；停止并等待子任务后按原会话、回复、streaming 条件终写，必须命中一行。终写失败按对象身份保留 unsaved；重试复用会话锁和终写，不联网。普通发送失败按原票和修订 `Admission.editing → 恢复可见输入 → saveDraft`，保留失败待写值。删除仍先取消、join，再清行与引用。 |
| `ProviderSettings` / `Refresh` / `ProviderAdapter` / `HostModelService` | 保存服务在同一写锁内解析保留值、更新代次及密钥；删除、重置和恢复使旧绑定失效。列表发起与合并分别准入；模型发起每轮准入，模板用量写回再验原票、模型和来源。网络、授权等待和工具执行均不占写锁。 |

没有新增 Room 表或迁移。`AppDb.draftWrites` 只接有限草稿写；生成仍由发起窗口生命周期管理。`upsertMessage` 只用于备份恢复。核验证据见 [Session 12 验收记录](core-1.0-acceptance.md)。

## Session 11 · 2F-1

`editDraft → Admission.editing → AppDb.draftWrites → SessionWrites → saveDraft`：按原恢复代次接收，锁内核对待写行身份，事务后按修订确认。附件命令同锁替换草稿文件行；发送按输入修订消费，失败回填同门登记并写入。删除提交后撤销待写值；清理额外保留 pendingPaths。恢复继续拒绝写者和未保存值。旧版 VM.saveInput 写点由 data/DraftWrites.kt 替代。

## Session 8 · 2D 请求与提交（`939ed98`）

`Binding.admit` 沿用 W → 服务锁 → Room 短事务，网络等待不持锁。聊天建行、检查点和终写仍属 `ChatPipeline`。`HostModelService` 在有效非空结果后才写 `last_plugin_usage`，事务内写前后检查调用 Job、注册表、会话投影与消息来源，旧恢复票、失效服务或模型拒绝提交。草稿仍经 `Root.dispatch → insertPreview → editDraft`；追加时复核当前来源。见 `Phase4IntegrationTest`、`ChatViewModelTest.pluginPreviewAndLateUsageCannotCrossRestore` 和 `PluginManagerTest.oldPreviewCannotSurviveReenableUpgradeOrUninstall`。

## Session 7.1 · 从回调到写入（起点 `b7e607a`）

以下补充 Session 7 表。`Root` 用 `key(epoch)` 重建页面不能撤销已交给外部的闭包。`SessionRoot.dispatch` 以该次组合的不可变 `epoch` 登记同步写者，覆盖 Main 上到 VM 的交接；异步任务继续用各自的写登记、任务身份或原票据。不能把 `collectAsState` 的实时值放到迟到的回调里重新读取。

| 生产回调 → 实际提交 | 交错证据（`RestorePageTest`，另标类名除外） |
|---|---|
| `ChatScreen` 输入、档位 → `editDraft/persistInput`、`cycleEffort` → 会话行；同门覆盖预览追加、附件配置/移除、发送/编辑/再生成、工具决定、会话提示、切叶、删除、历史、新建、重命名及 ModelPicker 两类选择 | `retainedDraftAndEffort` 保存旧 SetText、OnClick；`admittedPageWriteRefusesRestore` 用 Room 事务挡住真实档位写，预览在阻塞前生成。停止仍按 `ReplyRun` 身份。快速切换等保存后按原代次继续。 |
| `SettingsScreen` → `ParamsAndDataTab` 全局提示保存/清空、参数保存/重置；`NewChatDefaults` → 默认三项；`PromptScreen.write` → 新增/编辑/启停/删除 | 活表单跨代重放保存、开关，观察拒绝、比较库、重建后写入：`globalPrompt`、`parameters`、`defaults`、`promptSwitch`。默认项也需处理准入抛出的 IllegalStateException。 |
| `ProvidersAndModelsTab` 模型新增/修改/隐藏/删除、保存服务与自动刷新、手动刷新、删除服务、重置密钥；`RouteModesTab` 保存/删除模式与情况 | `model`、`providerSave`、`refresh`、`route` 回放隐藏、保存服务、刷新、保存模式；`refreshResponseAfterRestore` 等回环收到 GET 再恢复并放行响应，`Refresh.refreshOne` 在合并前核对原票。删除、密钥重置等同门分支按源码检查，未对用户密钥做破坏性回放。 |
| `ChatScreen` 两个 launcher → `Root.onAttach` → `importFiles` → `storeAttachment`；配置 → `inspectDocx` → `saveInput` | `oldActivityResultCannotConsumeNewPicker` 真实文件契约与 Registry 分发；图片共用 onAttach。`ChatViewModelTest.pausedDocx*` 真实 ZIP 后暂停，复核读者、原对象、删除及代次。 |
| `ActionDialog` → `HostModelService.invoke` → `last_plugin_usage`；`Root` 未保存栏 → `retrySave` → `finish` | `ChatViewModelTest.pluginPreviewAndLateUsageCannotCrossRestore` 检查来源 `ChatState.restoreEpoch` 和响应提交资格；`unsavedRetryCannotCrossRestore` 验证未决终写拒绝恢复、旧重试不改已恢复的同 ID 行。 |

## Session 7 · 从生产落点反查（Room 13）

范围为 `app/src/main` 的 DAO/SQL、Room 事务、文件、偏好及密钥操作；按 `Daos`、`Prompts` 的修改方法反向查调用，同时查 `execSQL`、`withTransaction`、文件流、移动和删除。以下表格更新 Session 6 清单。`W` = `Admission.write` 登记至 finally，`S` = W 内 `SessionWrites` 串行，`R` = 独占恢复，`A` = 活跃任务阻止恢复。S 不替代 Room 事务。直接 DAO、其他进程和另一库实例不获自动保护。

| 落点及实际所有者 | 准入、失效和失败策略 | 验证锚点 |
|---|---|---|
| `AppDb` SQL、默认 Prompt；`ChatMeApp → recoverStorage` interruptUnfinished/deleteOrphanAttachments | 建库迁移及启动专用，ready 前拒绝普通写；事务后扫描孤儿，失败保持关闭 | MigrationTest、Phase2DataTest |
| `ChatViewModel` upsertConversation、updateDraft、clearDraftAttachments、upsertAttachment、KEY_LAST_CHAT | S，输入事务；同步同库同会话增量，删除封 ID；落盘异常提示并留输入。重开在 S 外读文件，S 内核对附件及代次 | peerCannotRelabelOldInputOrEraseAttachments、draftFailureDoesNotEraseInput |
| `ChatViewModel` updateTitle/updateSystemPrompt/updateSelectionWithRoute；`BranchTree.syncActiveBranch` deactivateAllMessages/activateMessages/updateCurrentLeaf | S，按原目标更新，切叶与删子树在事务中；运行中限制切叶，读失败显示错误 | ChatViewModelTest、Phase5BranchIntegrationTest |
| `ChatPipeline` 三入口 insertMessage、首发建会话/标题、consumeDraft、deleteDraftAttachment、upsertAttachment、切叶 | A + S，复查原叶、输入修订、模型与服务；短事务提交后立即接管，不补建终态，失败时只回填未改输入 | stopAtCommitBoundaryFinalizesOnceWithoutStartingNetwork、分支与附件测试 |
| 同任务 checkpoint、finish；retrySave | 检查点 A + 任务内串行；终写 S + 原会话、回复、角色、streaming 条件。失败 unsaved 禁生成和恢复，重试在 S 内复核身份，删除成功作废 | checkpointFailureTerminatesAndLateWritesCannotResurrect、finalWriteFailureIsVisibleAndDoesNotPretendToComplete |
| VM deleteAttachments/deleteMessages/deleteConversation、deleteAttachmentsForMessages/deleteMessagesByIds、放弃空会话 | 删除 W 内等终写再 S，子树 S；事务后清文件，失败解除封锁；空会话先查无持久行 | failedDeleteKeepsInputAndReopensWrites、Phase5BranchIntegrationTest |
| `Picked` 复制、`DocumentParser` 派生图、`ChatAttachments` 登记、`AttachmentFiles` 删除 | 临时文件归创建者，解析在 S 外；S 下复核登记、最后引用；预览/缩略图、配置、发送等读者阻止删除。跳过孤儿留待启动；清理失败不回滚已提交行 | pausedOcrDoesNotBlockDraftOrResurrectRemovedSource、draftFileLivesUntilLastOwnerReleasesIt |
| `SettingsScreen → Phase2Settings` 默认三项、参数四项、全局 Prompt、模型 upsert/setHidden/deleteModel、路由 upsertMode/deleteMode/deleteCasesForMode/upsertCases | 表单代次 W，数据层 setting 登记，批量事务失败回滚；`Root → PromptScreen` insert/edit/setEnabled/delete 同样按表单代次 W | Phase2DataTest、BackupRecoveryTest；未逐表单做 Compose 回放 |
| `ProviderSettings` 服务 upsert/delete、模型 markAllMissing/deleteForProvider、Keys.put/delete/reset；`Refresh` 模型 upsert/markMissingByRemoteIds | W 后服务锁；变更使绑定失效，库失败补偿密钥，补偿失败显式提示。刷新网络在门外，W 复核原代次与绑定。`mergeModels` 直接入口供测试 | Phase2DataTest、Phase4IntegrationTest |
| `HostModelService` last_plugin_usage | invoke 取票，网络后 W；恢复代次失效拒绝。插件来源修订不在本次完整证明范围 | pluginUsesOnlyConfirmedTextAndCancelsWhenBindingChanges |
| `ExportBackup.applyRestore` 对服务、模型、会话、消息、设置、路由、Prompt 合并，唯一生产 upsertMessage | R 排除 W/A/unsaved，Room 事务重比预览九组行及 streaming，失败回滚、不增代；取消预览不写；附件原件及草稿不从备份替换 | BackupRecoveryTest、restoreReloadsVisibleBranchWithoutOverwritingDraft |
| `PluginManager/PluginStore`、`Appearance/StyleImports`、`DocumentWriter/AttachmentPreview` | 独立目录、偏好与用户指定 URI；不在无密钥备份集合，非 R 保护。目录替换、设备偏好 apply 和外部文件写入不是同一事务 | PluginRecoveryTest、TravelsAppearanceTest、Phase4IntegrationTest |

`Admission.editing` 在投影前登记未保存会话，网络失败回填同样登记。`saveInput` 事务或发送消费成功只清匹配修订；删除提交及放弃空会话清理标记。R 拒绝尚未保存的编辑。快速会话切换在锁外等待保存任务，原会话及修订仍匹配才继续；失败保留输入并提示。见 `draftFailureDoesNotEraseInput`、`failedFirstDraftCannotBeDiscardedByNavigation`。标记不提供进程死亡后的持久性。

## Session 6 · 2C 实际写者（`db6d511`）

以下覆盖当前生产入口，后面的 2A 行号仅作历史对照。`AppDb.admission` 按打开的库实例共享；正式应用由 `ChatMeApp` 持有唯一实例。普通写登记计数，恢复忙时拒绝，成功递增恢复代次。`SessionWrites` 在登记期间串行会话命令；准入监视器只保护资格转换，不持有到 IO、网络、等待授权或 Job.join。Room 原始 DAO 是内部存储原语，直接调用并不会自动取得资格。

| 入口 | 持久化责任与协调 |
|---|---|
| `ChatMeApp`、`AppDb`、`Recovery` | 建库回调、Room 12→13 可空附件元数据、启动中断恢复及孤儿清理；完成前关闭普通准入，失败保持关闭。 |
| `ChatViewModel` | `SessionWrites` 下写最后会话、命名新建、选模、路由档位、标题、专属提示、草稿；选模不再重写草稿。打开/切叶/删子树经 `syncActiveBranch` 事务更新。删会话先封住 ID，取消并在会话锁外等终写，事务成功再清缓存、文件。 |
| `ChatPipeline` | 唯一运行由 `ReplyRun` 标识；发送/编辑/重新生成走 `PendingReply.commit` + `insertMessage`；发送消费草稿附件，编辑复制引用。每轮验证服务绑定。检查点串行，`ChatDao.finish` 按归属和 streaming 更新，失败由 `retrySave` 仅重试本地保存。`upsertMessage` 生产用途仅剩恢复。 |
| `ChatAttachmentManager`、`DocumentDraft` | 原件及派生页通过 `saveInput` 一起登记；本地文档快照 v1 含范围、正文、模式、页路径与 SHA-256，不进备份。删除在提交后复核全库路径；`readingFiles` 保护预览、导出、配置及生成，跳过的孤儿下次启动再查。 |
| `SettingsScreen`、`Root`、`PromptScreen` | `Phase2Settings.setting` 覆盖默认值、参数、全局提示、手工模型、显隐及路由；Prompt 新增/编辑/删除/启停统一经过 `write(epoch)`。 |
| `ProviderSettings`、`Refresh`、`HostModelService` | 服务、密钥增删重置及失败补偿先准入后服务锁；刷新网络在门外，提交复查代次和凭据绑定再合并。插件用量写前核对恢复代次。 |
| `SettingsScreen → ChatViewModel → ExportBackup` | 预览只读；确认后 `Admission.restore` 排他，Room 事务复查九组行及代次并合并，成功通知 VM 重读。取消丢弃计划。不同归属拒绝；采用冲突的带附件消息时分叉并改写导入子树 ID，避免错挂原件。 |
| 其他持久化 | 外观偏好、壁纸字体、插件目录及用户指定 URI 不属于无密钥备份的恢复集合，仍由各自所有者写入，不受 Room 恢复门保护。 |

## 2A 历史快照

以 `50985e3` 生产源码为准。路径相对 [app/chatme](../app/src/main/kotlin/app/chatme/)，行号供定位；DAO 定义见 `data/Daos.kt`、`data/Prompts.kt`。每次接管写入时核对旧调用是否移除，不能只改主发送入口。目标见[设计 §5、§11](architecture.md)。

| 业务 | 现状：入口 → 落点 | 期望与交接步骤 |
|---|---|---|
| 建库、启动恢复 | `data/AppDb` 建表、迁移和默认 Prompt；`ChatMeApp → data/Recovery:10` 中断未完成回复、删孤儿行，再调用 UI 文件删除 | 2B-0 独立沙箱先验证共存；2B-3 文件服务；2C-1 启动完成前拒绝竞争写入 |
| 草稿、新建、上次打开 | `ui/ChatViewModel:173–209,262` 写 `KEY_LAST_CHAT`、会话、草稿，清空再登记草稿附件；附件操作、预览追加也经输入保存 | 2C-3 按会话和输入修订提交，避免旧保存覆盖后来编辑 |
| 选模、路由、标题、提示词 | `ui/ChatViewModel:426–607` 写 `updateSelectionWithRoute/updateTitle/updateSystemPrompt`；发送也可填首句标题 | 2C-3 会话命令确定目标，区分本次请求与后续选择 |
| 编辑、再生成、发送 | `ui/ChatPipeline:269–271,343,456–494` 写用户/助手、复制引用、建会话、消费草稿、登记原件及派生页、移除草稿引用 | 2C-2 三入口统一建行与取消交接；2C-3 校验输入修订及引用 |
| 流、工具、停止 | `ui/ChatPipeline:537,644` 周期及工具后 checkpoint，最终 `upsertMessage` 写正文、推理、记录、状态、用量和摘要 | 2C-1/2 共享运行身份，末次检查点后按会话、回复及 streaming 条件终写，不补建 |
| 打开、切叶、删除 | `data/BranchTree:176–180` 重置活跃标记、分批激活和更新叶；`ui/ChatViewModel:653,691–693,775–776` 删除草稿附件、会话或子树及引用 | 2C-3 事务切叶，先等终写，删除失败保留输入，提交后才清文件 |
| 文件 | `ui/Picked` 复制和删除，`DocumentParser:689` 写 PDF 派生页，`ChatAttachments.cleanupUnusedFiles` 核对引用，`Recovery` 扫孤儿 | 2B-3 集中私有文件操作；2C-3 最后引用释放才清理，共享和读取期间保留 |
| 恢复 | `ui/ChatViewModel:290 → data/ExportBackup:483–521` 在事务内合并服务、模型、会话、消息、设置、模式和情况、Prompt；保留本机草稿及附件行 | 2C-4 与全部写者排他，提交后刷新。跨会话消息 ID 或服务地址/协议冲突须整批回滚 |
| 服务、密钥、刷新 | `SettingsScreen → data/ProviderSettings:55–95 → secure/Keys` 重置、写删及失败补偿；服务修改/删除涉及模型；`data/Refresh:58–61` 更新模型和缺失标记 | 2C-1/4 复核服务绑定代次，统一锁序，防旧刷新覆盖恢复 |
| 默认值、参数、模型、路由 | `SettingsScreen → data/Phase2Settings:28–31,86–92,196,228–243,281–292` 写设置、模型及隐藏状态、模式和情况 | 2C-4 所有设置入口参加恢复协调，保留批量事务 |
| Prompt、最近用量 | `ui/Root → PromptScreen:138–140,202,281` 直接新增、编辑、启停、删除；`ui/HostModelService:102` 写 `last_plugin_usage` | 2C-4 收回旁路；2E 提交用量前核对来源，设备用量不备份 |
| 插件目录 | `plugins/PluginManager.start/change → PluginStore.load/save` 启动标记、隔离、安装/开关/卸载/安全模式、原子替换后发布 | 2B-1 按 ID 持久化；2E 同修订发布，失败保留旧状态 |
| 设备外观、用户文件 | `ui/StyleImports/Appearance` 写偏好、替换壁纸和字体；`DocumentWriter/AttachmentPreview` 写用户选择的 URI | 设备偏好不混入备份；2E 宿主在写入前复核插件资格，文件选择结果只消费一次 |

## 2A 时的冲突与待决风险（历史）

`BackupRecoveryTest` 用内存 Room 比较失败前后九组行，覆盖先插入其他会话或服务、随后遇到冲突的整笔回滚。另有同会话同 ID 的反例：先保存时间 4 的回复及其后续问题，再恢复时间 2 的同 ID 回复。本机较新正文和摘要被替换，当前叶回到导入回复，原后续问题仍在但不活跃。**这是当前行为，不是保留要求**；2C 按 §13 决策替换测试。双 VM、提交瞬间取消和迟到写等时序反例随相应修复交付。
