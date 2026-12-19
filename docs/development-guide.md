# Windows 开发与验证

在目标工作树根目录打开 PowerShell。准备 JDK 21、Android SDK Platform 35、Build Tools 34.0.0、platform-tools。使用仓库 [Gradle 8.9 Wrapper](../gradle/wrapper/gradle-wrapper.properties)。[Core](../core/build.gradle.kts) 用 JDK 21 工具链，[App](../app/build.gradle.kts) 编译目标 17，最低 API 26。

```powershell
git status -sb
git log -1 --oneline
git worktree list
& "$env:JAVA_HOME\bin\java.exe" -version
if (-not $env:ANDROID_HOME) { $env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk" }
$adb = "$env:ANDROID_HOME\platform-tools\adb.exe"
.\gradlew.bat --version
```

SDK 不在默认位置时设置实际 `ANDROID_HOME` 或本工作树的 `local.properties`。首次运行需下载依赖，缓存齐全可用 `--offline`。不复制其他工作树的缓存或签名材料。

## 验证矩阵

按影响取并集。类名用 `git ls-files '*ChatPipelineTest.kt'` 定位；`test` 是 JVM，`androidTest` 需要设备。新行为和修复先补能区分改动前后的断言。

| 改动 | 至少运行或检查 | 重点 |
|---|---|---|
| 文档 | `git diff --check`，核链接、符号和命令 | 链接有效、示例与当前代码或方案一致 |
| [技能中心](skill-center.md) | `SkillFormatTest`、`SkillManagerTest`、`SkillSelectionTest`、`SkillIntegrationTest` | 导入、停用、预算、选择、独立试用、原消息与分支不变 |
| 模板宿主 | `ExtensionsTest`、`PluginApiV1Test`、`PluginManagerTest`、`ExtensionActionsTest`、`PluginRecoveryTest`；AI 加 `Phase4IntegrationTest` | 保存失败、旧预览失效、安全模式 |
| 本地工具 | 新工具测试、`UnitConverterTest`、`ApiTest`、`ChatLogicTest`、`PackageBoundaryTest`、`Phase4IntegrationTest`；历史加 `BackupIntegrityTest` | [工具验收用例](internal-plugin-guide.md#验收用例) |
| 模型、协议和传输 | `ChatLogicTest`、`ApiTest`、`ChatPipelineTest`、`Phase4IntegrationTest`；凭据和列表再加 `ProviderInputTest`、`Phase2DataTest` | 路径、预算、取消、配置失效；同时覆盖聊天和模板 AI |
| 数据库 | `Phase2DataTest`、`BackupRecoveryTest`；结构变化加 `MigrationTest` 和导出 schema | 旧行保全、事务回滚、迟到写不复活 |
| 会话、回复、分支 | `BranchTreeTest`、`ChatViewModelTest`、`Phase5BranchIntegrationTest`；管线加 `ChatPipelineTest`，导出加 `ConversationExportTest`、`ExportBackupTest` | 编辑、重生、删子树、切换、停止、终写失败不重发 |
| 草稿、附件 | `ChatViewModelTest`、`RestorePageTest`；文件加 `PickedTest`、`DocumentIntegrationTest`、`Phase5BranchIntegrationTest`，解析加 `DocumentParserTest`、`AttachmentContentTest` | 输入、回填、最后引用、重建及同文件旋转对照 |
| 会话设置、恢复 | `Phase2SettingsTest`、`Phase2DataTest`、`RestorePageTest`；会话加 `ChatViewModelTest`；备份加 `BackupIntegrityTest`、`BackupRecoveryTest` | 默认值、重开、跨恢复旧回调、冲突和合并 |
| UI、主题、资源 | Debug 构建和实际操作；主题 `TravelsAppearanceTest`，Markdown `MarkdownParserTest`；资源和裁剪加 Release、lint、签名 R8 实显 | 深浅色、返回、旋转、字体、图片、公式 |
| 构建或依赖 | 两模块 JVM、Debug 和测试 APK、Release R8、Release lint；影响运行加设备启动及相关插桩 | ABI、依赖方向、裁剪和启动 |

跨层、写点、所有权或相关文件改名加 `PackageBoundaryTest`，人工复核别名和间接依赖。共享影响难界定时跑全套 JVM 和相关设备套件。

## JVM 与构建命令

按需选一行执行。`--rerun` 强制本轮执行。

```powershell
# 模板与 Core
.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --tests app.chatme.plugins.PluginManagerTest --rerun
# 已注册工具与边界
.\gradlew.bat :app:testDebugUnitTest --tests app.chatme.net.UnitConverterTest --tests app.chatme.net.ApiTest --tests app.chatme.ui.ChatLogicTest --tests app.chatme.PackageBoundaryTest --rerun
# 全部 JVM、调试与插桩 APK、发布构建分别执行
.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --rerun
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

核对 `core/build/test-results/test/`、`app/build/test-results/testDebugUnitTest/` 的 XML 类名、数量、失败、错误和跳过。`UP-TO-DATE` 不算本轮实跑。Release 默认产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`，未签名不可安装。lint 报告在 `app/build/reports/`。

## 设备与插桩

沿用开头的 `$adb`。只选空白 AVD 或专用测试机，使用模拟服务、假凭据和合成数据。

```powershell
& $adb devices -l
$serial = Read-Host '隔离设备序列号'
& $adb -s $serial shell getprop ro.build.version.sdk
& $adb -s $serial shell getprop ro.product.cpu.abilist
& $adb -s $serial shell pm path app.chatme.coredev
& $adb -s $serial shell pm path app.chatme.coredev.test
```

`-r` 会覆盖安装。核对设备、已有数据归属、两包的实际 ID 和签名，确认来自同一轮 Debug 构建后逐条安装，均返回 `Success` 再运行。

```powershell
& $adb -s $serial install -r -t app/build/outputs/apk/debug/app-debug.apk
& $adb -s $serial install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner'
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.Phase4IntegrationTest#textOpenAi' $runner
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.Phase4IntegrationTest' $runner
& $adb -s $serial shell am instrument -w $runner
```

检查过滤条件、崩溃信息和末尾 `OK (N tests)`。`connectedDebugAndroidTest` 会自动安装或卸载，仅限所有连接目标都可丢弃时使用。

## 安装前核对与性能对照

正式发布前核对签名、包名、ABI（仅 ARM64）、SHA-256、以及 API 26 与新版本设备。已发布 2.x 与 3.0 签名不同，不能覆盖安装。

性能对照使用 [Measure-ChatMe.ps1](../tools/Measure-ChatMe.ps1)（仅接受 `app.chatme.coredev` 或 `app.chatme.coredev.perf`）：

```powershell
$env:Path = "$env:ANDROID_HOME\platform-tools;$env:Path"
$pkg = 'app.chatme.coredev'
$scenario = 'empty-DEFAULT'
$out = 'build/bench/' + (Get-Date -Format yyyyMMdd-HHmmss)
New-Item -ItemType Directory -Path $out -Force
.\tools\Measure-ChatMe.ps1 -Package $pkg -Serial $serial -Scenario $scenario -OutFile "$out/base.json"
# 安装候选包后同条件对比
.\tools\Measure-ChatMe.ps1 -Package $pkg -Serial $serial -Scenario $scenario -OutFile "$out/candidate.json" -Baseline "$out/base.json"
```

## 验收记录模板

```text
提交 / 版本 / 包名 / APK SHA-256 / 证书摘要：
设备 / API / ABI / 构建方式 / 数据与场景：
安装起点 / 数据保全证据 / JVM、插桩、Release lint 报告：
功能项：步骤 → 预期 → 实际 → 截图或日志路径
性能：基线 → 候选；冷启中位数 ms / 增幅 / PSS KiB / 卡顿帧占比 / 首字 ms
结论：通过项 / 失败项 / 未测项和原因 / 发布阻塞：
```

## 提交与交接

核对 `git diff --stat`，仅暂存任务路径，检查 `git diff --cached --check`。契约变化同改对应指南，按[任务单](../AGENTS.md#任务单格式)记录实际结果。
