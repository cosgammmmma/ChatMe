# Core 1.0 开发与定向验证

## 在 Windows 工作树启动

在目标工作树根目录打开 PowerShell。先读 `git status -sb`、`git log -1 --oneline`、`git worktree list`；核对用户指定分支、基线和已有改动。已在独立工作树就原地开发。需要隔离新任务时，从确认过的提交执行 `git worktree add -b <新分支> <新目录> <起点>`（替换占位符），再进入新目录；不要切换或清理另一工作树。

[历史验证环境](core-1.0-final-acceptance.md)：Windows 11、JDK 21、Gradle 8.9、Android SDK Platform 35。使用仓库 [Wrapper](../gradle/wrapper/gradle-wrapper.properties)，安装 Build Tools 34.0.0 和 platform-tools。[:core](../core/build.gradle.kts) 用 JVM toolchain 21；[:app](../app/build.gradle.kts) 编译目标 Java/Kotlin 17，minSdk 26，compile/target 35。不要据此把 Gradle JVM 降到 17。

```powershell
# JAVA_HOME 指向本机 JDK 21 根目录；以下 SDK 路径按实际安装调整
& "$env:JAVA_HOME\bin\java.exe" -version
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
.\gradlew.bat --version
```

新工作树不继承被忽略的 `local.properties`。可用上述环境变量，或在该工作树根单独写 `sdk.dir=C:/实际路径/Android/Sdk`。不复制其他工作树的 `.gradle/`、`build/` 或签名文件。首次运行需可取得 Wrapper 与依赖；缓存完整时给 Gradle 加 `--offline`。命令逐条运行，失败先看对应任务日志。

## 验证矩阵

按实际影响取并集。类名可在下方对应源集搜索，默认跑列出的相关套件；若改动只涉及明确独立路径，可定向到方法，记录未覆盖范围。新行为和故障修复补能复现差异的断言。跨层依赖、所有权、写点或相关文件改名均加 `PackageBoundaryTest` 与调用者人工复核；共享影响难界定时扩大到全套 JVM 和相关设备套件。

| 改动 | 最小验证 | 要观察的结果 |
|---|---|---|
| 纯文档 | `git diff --cached --check`，逐一核相对链接、符号、示例；新 Kotlin 片段提取到临时测试编译执行；v1 教程跑 `PluginApiV1Test` | 按指南能找到实现、调用和测试；删除临时文件 |
| 独立 JSON / 官方示例 | [分发前自测](plugin-api-v1.md#分发前自测)；官方示例再跑 `:core:test`、`PluginManagerTest` | 预览、取消、分支隔离、升级、禁用、卸载、重启，AI 另行确认 |
| 新增本地工具 / 注册 | 新工具单测、`ApiTest`、`ChatLogicTest`、`PackageBoundaryTest`、`Phase4IntegrationTest`；改历史加 `BackupIntegrityTest` | 默认关闭、多工具选择、三协议授权与回填、停止、撤销、无实现仍读历史；见[工具指南](internal-plugin-guide.md) |
| 模型计划、协议或传输 | `ChatLogicTest`、`ApiTest`、`ChatPipelineTest`、`Phase4IntegrationTest`；列表/凭据再加 `ProviderInputTest`、`Phase2DataTest` | 选中路径、预算、用量缺项、取消、配置失效；共享传输同时测聊天与模板 AI |
| 数据库及存储 | `Phase2DataTest`、`BackupRecoveryTest`；schema 变化加 `MigrationTest` 和核对导出 schema；回复写入加 `ChatPipelineTest`、`ChatViewModelTest` | 旧行保全、事务失败回滚、迟到写不复活、终写失败不重发 |
| 会话、分支、回复 | `BranchTreeTest`、`ChatViewModelTest`、`Phase5BranchIntegrationTest`；管线加 `ChatPipelineTest`，导出加 `ConversationExportTest`、`ExportBackupTest` | 编辑、重生、删子树、切换不停、停止只命中原任务、重开路径一致 |
| 草稿、附件 | `ChatViewModelTest`、`RestorePageTest`；文件加 `PickedTest`、`DocumentIntegrationTest`、`Phase5BranchIntegrationTest`，解析加 `DocumentParserTest`、`AttachmentContentTest` | 快速输入、失败回填、重建、最后引用、旧选择器回调；选择器改动用同一会话同一文件对照旋转与不旋转 |
| 模板注册、管理、预览 | `ExtensionsTest`、`PluginApiV1Test`、`PluginManagerTest`、`ExtensionActionsTest`、`PluginRecoveryTest`；AI 加 `Phase4IntegrationTest` | 未就绪不可用、保存失败保留旧表、安全模式、旧预览失效、取消后不追加 |
| 配置、会话设置与恢复 | `Phase2SettingsTest`、`Phase2DataTest`、`RestorePageTest`；会话级加 `ChatViewModelTest`；备份/恢复加 `BackupIntegrityTest`、`BackupRecoveryTest` | 新建与重开、旧回调、恢复互斥、冲突与合并；持久字段叠加数据库行，详见[设置路径](core-api.md#新增会话级设置) |
| UI、主题及资源 | `assembleDebug` + 相关界面操作；主题看 `TravelsAppearanceTest`，Markdown 看 `MarkdownParserTest`；资源和裁剪敏感改动再跑 Release 构建、lint 和签名 R8 设备检查 | 深浅色、默认样式、返回/旋转、可读性；图片、字体、公式实际绘制，不以语义树替代 |
| 构建及依赖 | 两模块 JVM、Debug、插桩 APK、Release R8、Release lint；影响运行加隔离设备启动及相关插桩 | 依赖方向、ABI、裁剪、资源、启动与关键入口 |

## JVM 与构建命令

测试根目录：[Core JVM](../core/src/test/kotlin/app/chatme/core/) · [App JVM](../app/src/test/kotlin/app/chatme/) · [Android 插桩](../app/src/androidTest/kotlin/app/chatme/)。App 类名前缀 `app.chatme` 加目录包名（如 `ui`、`data`、`plugins`、`net`），不要用安装包 ID 作类名前缀。

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest
.\gradlew.bat :core:test --tests app.chatme.core.PluginApiV1Test
.\gradlew.bat :app:testDebugUnitTest --tests app.chatme.net.ApiTest.calculatorPrecisionAndOneShotExecution
.\gradlew.bat :app:testDebugUnitTest --tests app.chatme.PackageBoundaryTest
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

需要本轮实跑时给对应测试任务加 `--rerun`，例如 `:app:testDebugUnitTest --tests app.chatme.plugins.PluginManagerTest --rerun`。尤其注意 App 测试读取 `examples/`，只改 JSON 时可能命中旧缓存。查 `core/build/test-results/test/`、`app/build/test-results/testDebugUnitTest/` XML，核对实际类、失败、错误与跳过。`UP-TO-DATE` 不是本轮执行。`PackageBoundaryTest` 扫两模块 main Kotlin/Java，是词法检查；别名、间接依赖和新增文件名需人工核对，不为过关放宽白名单。

Release 开启 R8 和资源裁剪，默认产物 `app/build/outputs/apk/release/app-release-unsigned.apk` 仅 arm64-v8a，未签名不能直接安装。检查 `app/build/reports/` 的 Release lint 报告；涉及运行时裁剪时，用经确认的隔离测试签名包在 ARM64 真机核对。Debug 与测试签名不得互相强覆。构建成功不能代替安装、目视或正式升级验证。

## 设备与插桩

优先空白 AVD 或明确可写的专用开发设备。只用合成会话、测试附件、假凭据和本机模拟服务。先用 `& $adb devices -l` 确认序列号，再在同一 PowerShell 会话执行：

```powershell
$serial = Read-Host '隔离设备序列号'
& $adb -s $serial shell getprop ro.build.version.sdk
& $adb -s $serial shell getprop ro.product.cpu.abi
& $adb -s $serial shell pm path app.chatme.coredev
& $adb -s $serial shell pm path app.chatme.coredev.test
```

核对构建配置、两 APK 的实际包名、签名、已有安装和数据归属。`-r` 会覆盖，工作树不隔离设备数据；不明确就换空白设备。不得卸载、清空或覆盖真实用户包。确认两包来自同一工作树本轮构建后，逐条安装并检查 `Success`：

```powershell
& $adb -s $serial install -r -t app/build/outputs/apk/debug/app-debug.apk
& $adb -s $serial install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner'
# 按需选方法、类或全套
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.Phase4IntegrationTest#textOpenAi' $runner
& $adb -s $serial shell am instrument -w -e class app.chatme.ui.Phase4IntegrationTest $runner
& $adb -s $serial shell am instrument -w $runner
```

检查 runner 末尾 `OK (N tests)`、过滤条件和崩溃信息，不能只看进程退出码。`connectedDebugAndroidTest` 有自动安装/卸载副作用，仅在全部连接目标均可丢弃时考虑。模拟器适合交错回归；涉及选择器、旋转、后台、进程死亡和原生渲染时补实际操作。涉及系统兼容性时选受影响 API（含最低或中间版本），高版本 AVD 不代替低版本，x86_64 不证明 ARM 性能。

## 提交与交接

一个任务一组可复核的提交。先看差异，仅 `git add` 明确路径，检查 `git diff --cached --stat`、`git diff --cached --check` 和暂存内容，再本地提交并核对 `git status -sb`。不提交 SDK 路径、密钥、用户文件或临时产物。新 Session 交接写清分支/起止提交、影响范围、实际命令、设备/API、结果、未测项和阻塞原因；定向和全套重合不重复计数。

**文档随契约同改**：重命名或调整调用者时用 `git grep` 反查旧符号、路径和测试过滤器。所有权改 [core-api](core-api.md) 与[写点](core-write-sites.md)，工具示例改[内部指南](internal-plugin-guide.md)并重编，外部字段改 [v1](plugin-api-v1.md) 并跑教程，命令和验证要求只在本页维护。保留历史报告原始结论，必要时新增带基线的记录。发布门禁与已接受债务见[开发交接](core-1.0-handoff.md)。
