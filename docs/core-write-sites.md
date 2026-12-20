# 写入点清单

新增写入时直接更新对应行。路径相对 [App 源码](../app/src/main/kotlin/app/chatme/)。追溯旧实现见[分阶段记录](core-write-sites-history.md)。

## 先确认三个问题

1. **谁发起？** `Root` 用发起时的 `epoch` 调 `Admission.dispatch`，异步操作继续用原票 `write(epoch)` 或原运行身份。页面重建不会撤销旧回调，不能在回调里重取当前票或当前会话。
2. **谁串行？** [Admission](../app/src/main/kotlin/app/chatme/data/Admission.kt) 管整库准入。`db.admission.writes.withLock` 使用整库共享的 `SessionWrites`，不是每窗口或每会话一把锁。多行一致性另靠 Room 事务。网络、用户批准、解析和等待任务退出放在会话锁外。
3. **何时算完成？** 提交后才发布状态、确认修订或释放文件。启动恢复完成前禁止普通写入。备份恢复排斥写者、运行、待写草稿与未决终写。

## 会话与回复

| 操作 → 实际写者 | 提交条件与失败处理 | 回归 |
|---|---|---|
| 启动 → `AppDb`、`Recovery.recoverStorage` | 迁移、默认提示、标记中断、删除孤儿行，事务后清文件；失败保持关闭，不重放请求 | `MigrationTest`、`Phase2DataTest` |
| 打字、追加预览、系统分享文本、失败回填 → `Admission.editing → AppDb.draftWrites → DraftWrites.saveDraft` | 按库和会话登记待写值，入锁核对象，按修订确认。`files=null` 保留附件，空列表清空。系统分享（`MainActivity / Root → ChatViewModel.receiveShare`）在存在活跃回复、历史消息或附件超限时切新草稿会话，不打断原 `ReplyRun`。失败保留输入并阻止恢复；库作用域只做有限本地保存，内存不抗强杀 | `ChatViewModelTest`、`RestorePageTest`、`SharePayloadTest` |
| 选择、系统分享附件、配置、移除附件 → `Picked / DocumentParser → ChatAttachments → AttachmentFiles` | 绑定发起会话和代次，入锁复核再交接。未交接文件（含自动渲染的 PDF 页面图）归创建者清理。`cleanupUnusedFiles` 检查全库引用、待写路径、额外保留和读者，不能按单条消息删原件 | `PickedTest`、`DocumentIntegrationTest`、`DocumentParserTest` |
| 新建、标题、提示、模型选择、最近会话 → `ChatViewModel → Daos` | 按原会话定向写，快速会话可尚无行；重开在锁外读文件，锁内再验代次与引用 | `ChatViewModelTest` |
| 切叶、删子树 → `BranchTree.syncActiveBranch` 及 VM | `parentId` 和 `currentLeafId` 决定路径，事务同步 active。删会话先封 ID，锁外取消并等待运行，再入锁删行；失败解除封锁，成功后清待写和无引用文件 | `Phase5BranchIntegrationTest` |
| 发送、编辑、重生 → `ChatPipeline.startReply → RoomReplyStore.create` | 认领后预检，入会话锁，经 `Binding.admit` 复核服务、模型、运行和原叶。发送核对文本和修订、消费草稿并移交附件；编辑建兄弟问题并复制引用；重生复用父问题。同事务插入助手、切叶，短不可取消段接管已提交行 | `ChatPipelineTest`、`Phase5BranchIntegrationTest` |
| 流式与工具结果 → `RoomReplyStore.checkpoint / finish` | 定时及工具完成后串行检查点。子任务退出后终写；都按原会话、回复 ID、assistant、streaming 条件更新一行。失败不补建。终写失败保留 `unsaved`，阻止新回复；`retrySave` 核对原对象，只重试落盘 | `ChatPipelineTest`、`ChatViewModelTest` |

## 配置、恢复与独立文件

| 操作 → 写者 | 必须保持的行为 | 回归 |
|---|---|---|
| 参数、默认项、模型、路由、提示 → `Phase2Settings`、`Prompts` | 按表单原票准入，批量写事务回滚。旧页面不可跨恢复保存 | `RestorePageTest`、`Phase2DataTest` |
| 联网搜索设置与密钥 → `WebSearchSettings / Keys` | 原生联网开关、搜索后端与公网 HTTPS 地址按表单原票准入写 `AppSettingEntity`（参与无密钥备份）；搜索 API 密钥独立加密存 `Keys`（`web_search:api_key`），绝不入库或备份 | `WebPolicyTest`、`WebCapabilitiesTest`、`PackageBoundaryTest` |
| 服务与密钥 → `ProviderSettings / Keys`；列表与默认选模 → `Refresh` | 写准入后取服务锁。变更使旧绑定失效，库失败补偿密钥，补偿失败显式提示。列表请求与合并分别准入，合并复查绑定；仅在无有效默认模型时同事务自动写入推荐默认 `ChatDefaults` | `Phase2DataTest`、`Phase4IntegrationTest` |
| 模板 AI 用量 → `HostModelService` | 有效非空结果才写 `last_plugin_usage`，事务内复查任务、票、模型、注册表与消息来源；追加草稿另验 | `ChatViewModelTest` |
| v2 备份恢复 → `ExportBackup.applyRestore` | 预览可取消，提交排他且不可取消；事务复核本机快照、附件和 streaming，冲突按选择合并。生产 `upsertMessage` 仅此处使用。失败回滚，成功才递增代次并重读 | `BackupRecoveryTest`、`RestorePageTest` |
| 插件目录 → `PluginManager / PluginStore` | 串行保存，未就绪或保存中无可用命令，失败恢复旧表，不重启旧工作。安全模式暂停外部模板和技能调用 | `PluginManagerTest`、`PluginRecoveryTest` |
| 技能库 → `SkillManager.change` | 独立于聊天备份，串行写临时文件并原子替换 `catalog` 后发布。读取异常暂停使用，保存失败保留旧状态。聊天只扩展请求副本，独立试用不写会话或插件用量 | `SkillManagerTest`、`SkillIntegrationTest` |
| 外观和外部文件 → `Appearance / StyleImports / DocumentWriter / AttachmentPreview` | 偏好、导入文件、用户指定 URI 和插件目录独立于聊天恢复事务。导出复核来源和目标，文件失败单独反馈 | `TravelsAppearanceTest`、`Phase4IntegrationTest` |

## 新增写点时复制这一行

```text
| 用户动作 → 最终写入函数 | 原目标与代次；准入/锁/事务；失效、回滚和清理 | 正常用例、迟到回调用例 |
```

用 `git grep -n -E 'withTransaction|execSQL|openOutputStream|\.delete\(' -- app/src/main` 找候选，再按 DAO 方法名反查调用者。同步 [PackageBoundaryTest](../app/src/test/kotlin/app/chatme/PackageBoundaryTest.kt)，按[验证矩阵](development-guide.md#验证矩阵)补实际交错测试。
