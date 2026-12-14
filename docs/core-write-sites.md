# Core 1.0 · 写入点清单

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
