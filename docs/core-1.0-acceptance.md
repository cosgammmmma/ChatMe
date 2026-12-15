# Core 1.0 独立验收｜Session 10 · 2F · 2026-12-15

**C．验收不通过。** `chatme_core` 起点 `50c19e8`，工作区初始干净。2A–2E 的主要实现已落地，普通工具的解耦有实证；但真机新增用例抓到草稿写者消失后恢复仍被阻止，且控制器和凭据边界不满足 [§11](architecture.md#11-迁移路线与验收)。签名 R8 和性能矩阵也没有闭合。不能把原套件全绿等同于完成。

对象是单用户、单进程、一个生产 AppDb、多窗口可能同时操作的 Android 客户端。按 [原评审](architecture-review.md)、[写点](core-write-sites.md)、[基线](core-baseline.md)、[设备流程](device-checks.md)、[模板契约](plugin-api-v1.md) 和 README 查验；以 Git、生产调用和本次运行裁决差异。重点跟踪持久化、请求、授权及恢复，未逐行审计主题绘制和第三方库。

## 1. 从入口还原的实际结构

```mermaid
flowchart TD
  A[ChatMeApp / MainActivity] --> D[AppDb + Admission / Recovery]
  A --> H[PluginManager + PluginStore]
  H --> E[ExtensionHost / PluginState / frozen commands]
  E --> U[Root / ChatScreen / 设置页]
  U -->|dispatch epoch| V[ChatViewModel / ChatState / peers]
  V --> F[ChatAttachmentManager / AttachmentFiles]
  F --> D
  V -->|草稿、叶、删除| D
  V --> P[ui.ChatPipeline / ReplyRun]
  P -->|建行、检查点、终写| D
  P --> C[ChatLogic.planChat / ContextBuilder]
  P --> T[ToolRegistry / ToolCall]
  T --> L[LocalTool / calculator]
  P -->|Approval| U
  U -->|模板确认| M[HostModelService]
  M --> N[ModelTransport / ProviderAdapter / Api]
  P --> N
  N --> O[ToolProtocol / 三协议 HTTP SSE]
  N --> B[data.Binding / ModelEntity]
  D -->|Refresh / Approval| N
  U --> X[ConversationExport / DocumentWriter]
  V --> R[ExportBackup.previewRestore / applyRestore]
  R --> D
```

箭头含调用、依赖和事件流，非无环模块图。`:core` 是 JVM 值、JSON、文件及受限模板库；大量核心协调仍在 `:app`，尤其 `ui`。以下短路径以 `app/src/main/kotlin/app/chatme` 为根。

|责任|实际入口、写者及边界|判定|
|---|---|---|
|启动、会话、消息|`ChatMeApp.onCreate` 先关 ready，`Recovery.recoverStorage` 标记中断、清孤儿再放行；Room `AppDb/Daos` 持久化，`ChatViewModel` 新建、选模、搜索、删除|已实现；准入是调用约定，不是 DAO 自带|
|分支与当前路径|`BranchTree.resolveBranchPath/descendToLeaf/syncActiveBranch`；VM `switchBranch/deleteMessage`，管线编辑、重生建兄弟节点|已实现，事务仍分两处|
|草稿、附件|`editDraft → project → persistInput → saveInput`，库级修订，VM 本地 inputs；`ChatAttachmentManager` 导入/配置，`AttachmentFiles.readingFiles/cleanupUnusedFiles` 保护引用，`DocumentDraft` 记录选区|部分：见 F1；Picked/解析仍在 ui|
|运行与回复|`ChatPipeline.startReply → Admission.claim`，按库 CAS；ReplyRun 持 session、原叶、replyId、Job。`PendingReply.commit` 建行，`streamReply` 检查点，`finalizeReply/finish` 终写，失败留 unsaved、`retrySave` 只重写本地|主路径已实现；VM 生命周期子任务符合 §7，非后台常驻服务|
|上下文、预算、计划|`ChatLogic.requestHistoryForPath/requestHistory → planChat` 按路径、档位、提示、附件和视觉规划；`ChatPlan.roundBudget → toolTokens + ContextBuilder.outputBudget` 逐轮估算|已实现估算，不是精确 tokenizer|
|两种模型来源|聊天和 `HostModelService.invoke` 共用 `ProviderAdapter.stream → Api.streamChat`；模板仅发确认文本，另验来源、登记用量；`Binding.admit` 在发起前验恢复票、服务代次及模型|单轮已统一；凭据与依赖方向部分达标|
|工具与授权|`BuiltInTools → ToolRegistry.select/parse → LocalTool.prepare`，`ChatScreen` 展示预览，VM `decideTool → pipeline.decide`；`Approval` 挂在原运行，`ToolCall.execute` 一次消费|已实现，工具只收参数，未见完整聊天状态或 DAO 注入|
|模板管理|`MainActivity → PluginManager.start/change → PluginStore → ExtensionHost`；管理状态和命令同一快照，提交中关入口、失败回旧表；安全模式只停外部模板|已实现，工具开关另管|
|导出与恢复|`ChatState.exportSnapshot → branchForExport → format` 产 MD/JSON；模板只读 visibleBranch。`ExportBackup` 无密钥备份保留多分支，`previewRestore → applyRestore` 复查本机行、选择和事务；不迁移本机原件/草稿|主路径已实现，恢复受 F1 影响|
|UI 与投影|`Root.SessionRoot` 收集 VM、活动运行及注册快照，`dispatch(epoch)` 保护旧闭包；`project` 遍历同库 VM，按会话更新。设置、Prompt、外观仍有宿主直连|旧实现部分保留。未见 Compose/工具直接写回复，但管线仍用 ChatState 和 VM 回调|

## 2. 分阶段核验与故障交错

|阶段|本轮证据与回归边界|结论|
|---|---|---|
|2A|`ConversationExportTest/ExportBackupTest` 比较可见路径、旁支和私有字段，`PackageBoundaryTest` 含反例|通过其覆盖范围|
|2B|`PluginManagerTest` 跨 32 项重排、损坏/未知版本拒写；`ToolHistory` 静态值；Recovery 不再调 UI；`MigrationTest`、备份冲突及引用测试|主要目标通过|
|2C|共享运行和条件写已替代各页独占与无条件终写。新增清 VM 反例失败|未通过|
|2D|`ApiTest` 三协议、图像、断流、usage；Phase4 预算耗尽、重复调用、配置变化、确认文本与重试。模板和聊天共享端口，未证明模板 × 每协议全部端到端组合|部分通过，见 F2|
|2E|实测第二工具、五个 JSON、空工具集，详下|现有三类扩展机制成立|
|2F|新增失败、隔离及签名/性能缺口|未通过|

**并发与生命周期。** 以下为本轮设备套件执行的测试，不将历史 Session 7.1 的结论直接沿用：

- `ChatViewModelTest.twoViewModelsShareAdmissionAndStartupFence`、`responseCompletesInOriginalBranchWhileBrowsingElsewhere`、`deletingStreamingConversationWaitsForFinalSave`：抢占、切走继续、删会话等待收尾。`startReply:195–235` 先 claim 再启动，完成回调按对象释放。发起 VM 真正清除取消；普通切页不清 VM。
- `stopAtCommitBoundaryFinalizesOnceWithoutStartingNetwork`、`checkpointFailureTerminatesAndLateWritesCannotResurrect`、`finalWriteFailureIsVisibleAndDoesNotPretendToComplete`：检查点 Mutex、子协程退出、`NonCancellable` 收尾；`Daos:87–96` 按会话、ID、streaming 条件更新。提交边界测试不等于穷举最后一个 SSE 与停止同一瞬间的排序。
- `Phase4IntegrationTest.approvalStaysWithOwnerAndInvalidBindingStopsNextRound`、`repeatedCallIdNeverGetsSecondApproval`、`fourthCalculationIsBlocked`、`textRevoked`、`textCancelledDuringExecution`：授权等候不持事务，批准后及下一次 enqueue 前重新检查；已发请求不可撤回。
- `RestorePageTest` 13 项含旧选择器、刷新、默认值、草稿和重试；`pluginPreviewAndLateUsageCannotCrossRestore` 验迟到用量；`BackupRecoveryTest.promptAndMessagePreviewRechecksLocalDataAndRollsBackFailedBatch` 验预览后变动与回滚。`Admission.restore` 拒绝活动写者、运行、未落盘回复、脏草稿，成功才推进代次。
- `pausedDocx*` 四种交错、`pausedOcrDoesNotBlockDraftOrResurrectRemovedSource`、`peerCannotRelabelOldInputOrEraseAttachments`、`rapidConversationChangesAndNewChatDoNotApplyStaleState` 通过。`documentDraftRestoresExactUnitsAndRejectsChangedSource`、`diskReopenRetainsDraftFilesAndInterruptedCheckpoint` 证明重建和重开库，不等价于系统强杀。已覆盖的 7.1 时序未见重现；F1 是额外时序，未做提交二分，不能归咎 2D/2E。

## 3. 插件独立性与实际修改面

`git diff --exit-code a15ed01 6f20ec2 -- app/src/main core/src/main` 返回 0；完整差异只改 androidTest 下 `TextToolFixture.kt`、`Phase4IntegrationTest.kt`（+198/−2）。反查 `d1c64d9..50c19e8`，三协议回填曾硬编码 calculator，现在 `Api:333/383/459` 用 `writeDefinition`，`ToolStream.complete` 按表解析、`writeRounds` 按原调用写回。当前通用协议没有计算器字段判断。

`startText` 注入 `ToolRegistry(listOf(calculator, tool))`，替换的是宿主组装列表和网络端点；走实际 VM、管线、HTTPS MockWebServer、Room。测试直接调 VM 批准，未点击 Compose 对话框。`textReplay:141–218` 查两声明及 string/integer 参数，批准前零执行，OpenAI tool_call_id、Anthropic tool_use_id、Gemini 无虚构 ID 且保留 thoughtSignature，均两请求、一次执行。撤销工具后新库导入、空表重开、MD/JSON 仍可读。禁用、未知、错误参数、冲突、拒绝、异常、结果过长走失败路径。未发现按测试名走的生产特判。逐 APK 解压扫描全部 classes*.dex，`repeat_upper` 仅在 AndroidTest classes3.dex，Debug 和未签名 Release 无命中。

新增 `0cfa693`：从 examples 读取 `translate`、`quote-followup`、`plain-text`、`conversation-template`、`meeting-notes`，同目录安装，逐个调用真实 commands、禁用拒执行、内存构造 1.0.1 更新、仍禁用、启用验新文本、卸载拒执行，最后全禁用重开只剩内置且命令空。未改示例。该证据是宿主导入与执行，不等于系统文件选择器逐个手测。`oldPreviewCannotSurviveReenableUpgradeOrUninstall` 另验旧预览失效。

|下一项能力|最小实际改动|独立性|
|---|---|---|
|第三个同类本地工具|读 `Tools.kt`、`BuiltInTools.kt`、fixture；写定义、纯准备、无外部副作用执行，加入组装列表并测三协议|通用核心、管线、协议和 UI 无须改；随 APK 编译，非热装代码|
|新消息操作|v1 selectedMessage 模板 JSON；如内置则加清单|模板独立；新权限/自定义交互需宿主|
|新导出格式|visibleBranch 文本模板及允许的后缀|范围内独立；二进制、附件或新 MIME 需校验、导出和 URI 宿主|
|新供应商|兼容协议只配服务；全新协议改 Api、工具编码、模型发现、配置校验和 UI 选择等|无供应商注册机制|
|新主题|Appearance、Theme、设置、Root/ChatScreen 样式分支及资源|宿主改动|
|新渲染器|MessageContent/MessageBubble、解析、缓存与回退|宿主改动|
|新上下文来源|ChatLogic、ContextBuilder、预算、来源授权/失效与测试|改核心计划，尚无提供者链|

未实施项不作为本期缺陷；不建议为远程工具、任意运行代码或新 UI 类别预建框架。

## 4. 全关路径和工程验收

新增 `d2997cd` 真机 `chatAndRestoreWithoutAnyRegisteredTools`：不给 VM 任何工具，也不供给模板服务。新建命名会话、选模、挂本地文本、发送、编辑、重生三次抓包均无 tools；切回原叶、重建 VM、搜索命中、MD 不含旁支、同库无密钥恢复后仍有旁支。独立运行 0.771s 通过。另有 `switchingKeepsOriginalReplyUntilExplicitStop`、`streamFailureKeepsPartialReplyAndRestoresDraft`、Phase5 四项及上述磁盘重开、静态恢复。`Appearance` 无偏好回退 DEFAULT；Root 只因存储未就绪阻塞，基础导出无需命令表。代码与用例支持基础产品不需要可选插件。**未在同一次默认主题 UI 中逐步做完全部关停、停止、杀进程重开和文件选择**；同库导入不代替空库恢复。模板全禁用由独立宿主测试验证。

Windows、JDK 21、Gradle 8.9、SDK 35；首次未设 SDK 路径失败，设置进程 `ANDROID_HOME` 后离线执行。M531DA / API 36 / arm64-v8a，仅 `app.chatme.coredev` 与 `.test`，合成数据、本机模拟服务。首次核对已装基包和测试包 SHA-256 与本地完全相同（前缀 `2133a84fb302`、`02ecef4799bf`），新增测试后仅覆盖测试包。直接运行无过滤 runner，避免 Gradle connected 任务卸包，不声称跑过 connected 任务本身。

```powershell
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\sdk"
.\gradlew.bat --offline --continue :core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease
$adb="$env:ANDROID_HOME\platform-tools\adb.exe"
# 仅限已核对的隔离开发设备和匹配当前源的基包、测试包
& $adb -s $serial shell am instrument -w app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.ChatViewModelTest#clearedDraftOwnerMustNotOrphanRestoreFence' app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner
```

|项目|起点本轮重跑|增加测试后的有效结果|
|---|---|---|
|Core JVM|18/18|18/18，未改|
|App JVM|91/91|92/92，无跳过；包检查正反例均过|
|真机全量|137/137，76.628s|138/139，76.475s，唯一失败 F1|
|总计|246/246|**248/249**，定向重复不计数|
|Debug / AndroidTest|83,096,550 / 1,162,824 字节|基包未改，最终测试包 1,168,493 字节|
|Release|R8、资源裁剪、arm64 未签名构建通过|26,045,639 字节，未做签名安装|
|Release Lint|通过|XML 0 错误、9 警告、1 信息；含依赖、ABI、网络配置提示，非零告警验收|

本地证据：`core/build/test-results/test`、`app/build/test-results/testDebugUnitTest`、`app/build/reports/lint-results-release.xml`、`.gradle/2f-{device,repro,final-device}.log`，构建目录可清除；失败断言已纳入 Git。未改版本、主工作区或生产源。

## 5. 前后成本与性能

按 Git archive 中 app/core 的 `.kt` 物理行（含空行、注释，不含生成物），`d1c64d9` 为 `dca6fb5^`。测试含 JVM 与插桩。

|提交|生产 App + Core|JVM 测试|插桩|测试合计|
|---|---:|---:|---:|---:|
|Session 3 `2fe2ed6`|14858 + 679|2194|2972|5166|
|2B 前 `d1c64d9`|14858 + 679|2409|3022|5431|
|`50c19e8`|15720 + 683|2579|4216|6795|
|本轮增测后|15720 + 683|2612|4268|6880|

生产净增 866 行。两 main 目录差异 42 文件 +1584/−718。VM 863→983（跨窗口、恢复与选择仍聚集），Pipeline 709→717（运行身份、授权与终写），ChatLogic 254→286（计划），Api 726→742，ToolProtocol 132→163（删专用分支，增加通用回填），ExportBackup 587→681（冲突合并），Admission 新增 109。收益是同类变更影响面缩小，非文件变小。未见新建一个接管所有功能的管理类，但 Admission 已兼管代次、活跃、脏草稿、绑定和授权，不能继续随意加职责。

两份原始归档在工作区 `.gradle/2f-<rev>` 独立输出，`--offline --no-build-cache :app:assembleRelease :app:assembleDebug`，各 89 任务实际执行。旧包仅构建，未在真机安装正式 ID。

|单次观测|2B 前|当前|
|---|---:|---:|
|两构建总耗时|4m57s|4m46s|
|干净 Debug 字节|82,859,135|82,957,491|
|unsigned Release 字节|25,996,467|26,045,639|
|Release ZIP 内 dex 压缩字节|2,512,462|2,550,558|
|Release ZIP 内 so 压缩字节|14,295,008|14,295,008|

Release 增 49,172 字节，主要来自 dex；原生库压缩总量不变。开发 ID 与资源有变化，增量工作区 Debug 与干净包也不同；单次顺序构建受缓存、并行负载影响，不断言加速。

`Measure-ChatMe.ps1` 原脚本固定正式 ID，未直接运行。临时归档统一 `app.chatme.coredev.perf`、Debug 签名，内存中改包名、Activity 和焦点匹配。真机拒绝新包安装 `INSTALL_FAILED_USER_RESTRICTED`，未绕过；只读 API 37 x86_64 AVD 旧版安装后系统 UI 无响应，焦点检查中止。无有效成组样本。冷启动、PSS、启动卡顿、全关和示例启用差值、500 条滚动、首个可操作时间、首片延迟均**未测成**。Phase4 高频测试实证 60 个 SSE 片段最终文本完整、状态快照少于 30、流中不污染 Markdown 缓存，不是屏幕帧率或性能提升证据。

## 6. 分级问题与复验条件

未确认 P0。以下 P1 均阻碍完整验收；P2/P3 不阻碍。缺证据和已证实故障分列。

### F1 · P1 · 草稿保存排队时清除所有者，输入与恢复门脱节

`ChatViewModel.editDraft:700–704 → Admission.editing:82–86` 先标脏；`persistInput:266–277` 在 viewModelScope 等 `SessionWrites`。持锁时清除唯一 VM，任务被取消，没有进入 `saveInput:226–262` 的落盘及 `draftSaved`；`onCleared:916` 只移除窗口。新 VM 读不到输入，库仍认为有脏草稿，`Admission.restore:63` 拒绝整库恢复。不是已提交历史损坏，但可能丢最后输入；重编该会话并成功保存可解除，重启不会找回未落盘文字。

`d03dee1` 真机锁住写门 → 编辑 a 为 queued → clearAndJoin → 释放 → 同库新 VM 重开。定向 0.219s 和全量均报 `ChatViewModelTest.kt:113 AssertionError: draft must be recoverable or fence released`。直接断言两条件同时失效，恢复拒绝由源码判定。测试锁仅控制顺序，未注入生产异常。

**先修此项。** 使最新修订和待写值同属库级会话，或在清除时交接给有界持久化任务；核对代次/删除/新修订，失败保留可重试输入。不能只清标记让测试过。补快速新会话、双窗口接管、旧任务迟到、保存失败、实际 restore 及重新打开内容断言，再跑全套。

### F2 · P1 · §11 运行控制器隔离不足

普通发送即可观察 `ProviderSettings.providerCredentials → Binding(val key: String):45 → ChatPipeline.startReply:205 → streamReply:564–610 → ProviderAdapter`。绑定跨工具批准等待仍需复用；模板 `HostModelService.invoke:89` 也拿完整绑定。代次校验不等于运行层不持有原始凭据。未发现传给工具、落历史或写备份。另 `ChatViewModel:109–126` 固定构建适配器并传绑定方法，`ChatPipeline:53–66` 直接依赖 AppDb、ChatState、回调；VM→管线→绑定 VM 方法形成生命周期内对象环，不等于已发生泄漏。内存 Room 可换实例，不能据此宣称可替换存储协议或独立替换控制器。

将凭据读取留在受信发送端，计划与控制器只保留服务身份及代次；保留准入到 enqueue 的顺序。按现有建行/检查点/终写收窄存储接口，验证无 VM、无真实 Room 的控制器替身测试和配置失效测试，不另建第二套模型服务。

### F3 · P1 · 设备与发布门禁缺证据

按 §8、§11 和 `app/build.gradle.kts` 复跑只能产开发 ID 未签名 R8；本轮没有同签名安装、低 API 26/常用版矩阵、全关完整 UI、物理杀进程恢复、旋转/文件选择全链或可比性能数据。不能推断发布包 JNI、字体、缩减后资源或冷启动达标。须用获准隔离设备与签名条件复测；每组丢首次再取 11 次、等 3s 核对焦点，超 10% 双组改 21 次/5s，未解释不放行；同 500 条混合消息、草稿及附件按设备文档 30s 十次往返、三组记录。发布另验 ID、签名、版本和升级路径。

### F4 · P2 · 包规则遗漏真实依赖环

`PackageBoundaryTest:12–46` 词法扫描能抓 data/net→ui、部分功能包直引和限定名；但实际控制器在 ui、内置工具在 net，runtime 规则不约束它们。`data.Admission → net.ToolCall`、`data.Refresh → net.Api` 与 `net.ModelTransport → data.Binding/ModelEntity` 已构成包级环，检查仍过。非 Gradle 工程环，未见运行递归。按文件识别实际控制器和工具实现，冻结现有跨包边并加反例，先隔离绑定及授权契约再收紧，避免只改包名。

### F5 · P2 · 投影和旧入口增加维护成本

`ChatViewModel.project:921–927` 每次变更对缓存输入临时构造 ChatState 再拆 SessionInput；`ChatPipeline.flushUi:528–539` 每次刷新复制文本并 map 可见消息。长会话/多窗口放大分配，未证明掉帧。先测 500 条再改，优先直接更新输入值。`ContextBuilder` 位于 HostModelService 文件却被聊天使用，是定位成本，不是重复服务；导出富快照与模板窄投影承担不同数据范围，应保留。

### F6 · P3 · 测试仍依赖旧入口

检索 `currentBranchExport(` 只有 VM 定义及 Phase5 三处测试调用，页面走 `ChatState.exportSnapshot`；`ChatLogicTest` 还通过 VM companion 转调同名纯函数。未来可能测绿旁路。先把相同断言迁到真实入口，数据库查询断言可留测试辅助，再删无生产消费者的包装。未发现双模型管线或双回复写者。

## 7. 重构价值与最终裁决

原目标中，静态历史、受控终写、三协议复用、模板目录与普通工具解耦已产生实际价值。旧工具需动协议回填，第二实现现在无需改通用生产代码。现有基座足够继续维护受限模板和同类本地工具；个人借助 AI 可把模板任务限定在 v1、示例和契约测试，工具任务限定在定义、组装、fixture 和协议断言。涉及存储、模型、授权或上下文仍需读 Admission、VM、Pipeline、绑定和对应交错测试，不宜当普通插件交付。复杂度转移到跨窗口投影、恢复票、凭据代次与终写协调；先修 F1/F2 和补 F3，暂缓扩展类别。

|判断|结论|
|---|---|
|代码实施|2A–2E 主要切片存在；§11 尚有缺口|
|工程验收|未通过，保留红测及失败条件，不跳过|
|设备验证|单台 ARM64 Debug 真机全量已执行；跨版本、全关实操、强杀及性能待验|
|正式发布|不满足，未签名 R8 构建不能代替发布验证|

**最终 C。** 以 `50c19e8` 作为原套件通过的对照点，不是已通过 2F 的版本。修复提交按 F1、F2 分开，复测包含新增用例，补齐 F3 原始证据后重新裁决。无需回退用户数据。

## Session 11 · 2F-1

2026-12-15，起点 `bd28ff0`。M531DA API 36 核对开发包与测试包哈希后重跑 `d03dee1` 用例，0.224s 在 113 行失败。持写锁时编辑 queued，唯一 VM 清除取消排队任务，内容仅在窗口，Admission 只剩标记。另测得编辑写失败后成功发送 latest 仍留下 obsolete（`b22d740`）。

改动 `data/{Admission,AppDb,DraftWrites,AttachmentFiles}.kt`、`ui/{ChatViewModel,ChatAttachments,ChatPipeline}.kt`。按库保留最新行及必要的附件替换值，复用会话锁、修订与恢复门，避免留住窗口或重写未变文件。数据库任务随库关闭取消。失败重开可见、重新编辑重试；快速会话未建行可从待写值接管。发送提交核对修订后消费被替代的库值，回填失败仍持有文件。见写入点清单。

`cbefd27`、`b22d740` 增强原断言并新增 7 项，覆盖实际恢复、双窗口交接、迟到回调、快速新建及故障、DOCX 选区磁盘重开、删除、发送与回填。按 §4 命令离线重跑 Core 18/18、App 92/92（包边界 2/2），真机开发版 ChatViewModelTest 58/58（26.394s），无过滤 146/146（79.455s），合计 **256/256**。含 7.1 页面代次、并发解析、检查点、分支、恢复冲突和工具回放。Debug、AndroidTest、未签名 Release R8、Release Lint 均通过，Lint 0 错误 9 警告 1 信息。日志 `.gradle/s11-{red,gradle,final-target,full}.log`。

**F1 在单进程单库页面生命周期范围关闭**。配置重建通常复用 VM，实际清除另测；未做物理强杀或旋转实操，进程终止只能依赖已提交内容。持续写失败仍须重编保存后恢复。保留 Session 10 结论，F2/F3 另验。

## Session 12 · 2F-2

2026-12-15，`chatme_core` 从 `f3dd3f8` 起。保留上文 Session 10 的原裁决 C 和 Session 11 记录。以下是本轮分项复验，最终裁决留给 Session 13。

### F2 · 回复运行及凭据隔离：本轮范围关闭

1. `98a362c`：原 `providerCredentials → Binding.key → ChatPipeline / HostModelService` 以及运行层 `keyFor` 均移除。`ProviderAdapter.bind` 在服务锁内预检可用性，只返回服务行、epoch、generation、ticket。每轮 `ModelTransport.stream → Binding.admit → credential → beforeSend → Api.receive 内的 enqueue`；原恢复票、服务锁和 Room 短事务覆盖校验至入队，等待响应在外。模板复用传输；刷新列表按服务复核，合并另验。设置留空保留移入写锁。模型、协议、地址、删除、同内容恢复后旧绑定均在再次读密钥前拒绝，计数保持一次预检、零请求；另验改密钥、留空、重置、删除。批准期间变更阻止执行，执行期间变更阻止回传。三协议两轮核对认证头、请求体、历史、导出和备份，另测模拟 401 原样回显合成凭据时只返回状态摘要。
2. `29a3f17`：原管线直接收 AppDb、ChatState 和 VM 方法；现窗口侧 `ChatRequests` 处理三入口与路径、附件、计划，`ChatPipeline` 管认领、批准、流式检查点、停止、终写和本地重试。`ReplyCreation` 描述原子变更，`ReplyStore` 只暴露共享 Admission 与四项写操作；`RoomReplyStore` 复核原叶、修订、模型和服务后同事务建行。生成仍是发起 VM 子任务，清除会取消，其他窗口只投影或操作原运行。提交后不可取消接管、失败回填及旧修订拒绝见[写入点](core-write-sites.md)。未新增常驻任务、模块、依赖、表或格式。
3. `ChatPipelineTest` 无 Compose、VM、Room 实例或网络，真实控制器接内存存储与替身传输，断言先建行、部分正文检查点、终写故障、未保存阻挡新运行、两次重试只成功一次且总发送一次、取消后唯一 stopped 和释放。它证明运行可独立驱动、替换存储及传输，不证明 UI 规划或整个持久层可替换。真机仍用 Room 和模拟服务验证提交边界、条件写、Session 11 失败待写、附件恢复及双窗口接管。

### F4、F6 与成本

- `2170a4b`：实际文件、声明、同包简单名及限定引用反例覆盖控制器、计划、运行、工具、读密钥与写点；反射固定 Binding 四字段。`net → data` 反向边随适配器迁出消除；按文件冻结 `data → net` 的 Admission、Refresh、ModelTransport、ExportBackup、ProviderSettings 既有符号。词法检查不具备编译器级别的别名、间接调用和数据流分析能力。
- `39fedf7`：删 `currentBranchExport` 和 VM 纯函数转发，页面和 JVM 直接调生产逻辑。Phase5 以测试辅助保留库路径断言，同时检查真实可见分支与 JSON 附件名。保留 `ContextBuilder`、富导出及模板窄投影，各有实际职责。F5 等性能测量。
- `git diff --shortstat f3dd3f8 2170a4b -- app/src/main core/src/main`：12 文件，生产 **+630 / −667，净 −37 行**，含拆分和移动。代价是多一处窗口准备与运行交接、一个存储接口及其生产实现；复用现有 Admission、会话锁与模型端口。

### 门禁及剩余项

按 §4 离线执行 `:core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease`。Core 18/18、App 97/97（包边界 4、独立控制器 2，JVM 零跳过）。M531DA API 36 仅覆盖安装 `app.chatme.coredev` 及 `.test`，Phase4、Phase5、Phase2Data、ChatViewModel 定向 **106/106**（52.845s）；无过滤 **150/150**（81.556s）。合计 **265/265**，较 256 增 9，定向不重复计入。Debug、AndroidTest、未签名 Release R8 和 Release Lint 通过；Lint 0 错误、9 警告、1 信息。日志 `.gradle/s12-{final,target,full}.log`，报告见各模块 `build/test-results` 与 `app/build/reports/lint-results-release.xml`。

本轮范围未发现新增生产阻断。F3 仍阻断整体验收：签名 R8、版本矩阵、全关 UI、物理强杀、旋转与文件选择、可比启动与 500 条消息性能等须另取证。可进入 Session 13 复验，不能据此宣告 Core 1.0 完成或放行发布。
