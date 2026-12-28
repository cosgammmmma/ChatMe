# Windows 开发与验证指南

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

## 一、验证矩阵

按改动影响取并集。类名用 `git ls-files '*ChatPipelineTest.kt'` 定位；`test` 是 JVM，`androidTest` 需要设备。新行为和修复先补能区分改动前后的断言。

| 改动范围 | 至少运行或检查 | 关注重点 |
|---|---|---|
| 文档 | `git diff --check`，核链接、路径与命令 | 链接有效、与当前源码或 [改造方案](refactor-plan.md) 一致 |
| 统一能力内核 / 插件包 | `Capability*Test`、`PackageBoundaryTest`、对应能力包单测与集成测试 | 注册 ID 唯一、插件不互调、`PluginContext` 不泄密、开关持久化 |
| 本地与联网工具 | 新工具测试、`UnitConverterTest`、`WebPolicyTest`、`WebCapabilitiesTest`、`ApiTest`、`ChatLogicTest`、`PackageBoundaryTest` | 三协议声明/分片/结果关联、强制 HTTPS 禁重定向、撤销与失败降级 |
| 技能与自动匹配 | `SkillFormatTest`、`SkillManagerTest`、`SkillSelectionTest`、`SkillIntegrationTest` | 导入/停用/预算、独立试用不污会话、按需激活不越权 |
| 模型、协议、Loop 与插话 | `ChatLogicTest`、`ApiTest`、`ChatPipelineTest`、`Phase4IntegrationTest`；凭据加 `ProviderInputTest`、`Phase2DataTest` | 预算、柔和插话排队与轮次状态、取消、配置失效不改投 |
| 数据库与迁移 | `Phase2DataTest`、`BackupRecoveryTest`；表结构变化加 `MigrationTest` 与导出 schema | 旧行保全、事务回滚、迟到写不复活 |
| 会话、回复、分支与产物 | `BranchTreeTest`、`ChatViewModelTest`、`Phase5BranchIntegrationTest`、`ConversationExportTest`、`ExportBackupTest`、`OutgoingArtifactsTest`、`LocalToolsContractTest` | 编辑、重生、删子树、切换、停止、终写失败不重发；产物类型注册与写点归属、同 ID 跨类型拒绝、卡片降级 |
| 草稿、系统分享与附件 | `ChatViewModelTest`、`RestorePageTest`、`SharePayloadTest`、`PickedTest`、`DocumentIntegrationTest`、`DocumentParserTest`、`AttachmentContentTest` | 输入回填、最后引用、旋转对照、不打断活跃回复；草稿复制/分享与日历导出只在用户点击时启动 Intent、无处理应用只提示不崩溃 |
| 后台运行、通知与权限 | `ReplyRunServiceTest`、`PackageBoundaryTest`；API 33+ 与 API 26 分别验证 | 前台服务启停时机、零写点零密钥、通知不含正文/密钥/路径、点击回到运行所属会话、拒绝通知权限仍可运行、过期点击被忽略 |
| 设置、恢复与备份 | `Phase2SettingsTest`、`Phase2DataTest`、`RestorePageTest`、`BackupIntegrityTest`、`BackupRecoveryTest` | 默认值、跨恢复旧回调被拒、冲突合并、备份不含密钥 |
| UI、主题与拆分页 | Debug 构建实测、`TravelsAppearanceTest`、`MarkdownParserTest`；资源与裁剪加 Release、lint、R8 | 深浅色、返回、旋转、字体、图片、公式、卡片插槽 |
| 构建或依赖 | 两模块 JVM、Debug 与测试 APK、Release R8、Release lint；影响运行加设备插桩 | ABI（ARM64）、依赖方向、裁剪与冷启动 |

跨层、写点、所有权或文件拆分改名必跑 `PackageBoundaryTest`。

## 二、JVM 与构建命令

按需选一行执行，`--rerun` 强制本轮实跑：

```powershell
# Core 模块与边界测试
.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --tests app.chatme.PackageBoundaryTest --rerun
# 工具、协议与对话管线
.\gradlew.bat :app:testDebugUnitTest --tests app.chatme.net.UnitConverterTest --tests app.chatme.net.ApiTest --tests app.chatme.ui.ChatLogicTest --tests app.chatme.ui.ChatPipelineTest --rerun
# 全部 JVM 测试
.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --rerun
# 调试、插桩与发布构建
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
.\gradlew.bat :app:assembleRelease :app:lintRelease
```

核对 `core/build/test-results/test/`、`app/build/test-results/testDebugUnitTest/` 中的 XML 结果，`UP-TO-DATE` 不算本轮实跑。Release 默认产物为 `app/build/outputs/apk/release/app-release-unsigned.apk`，lint 报告在 `app/build/reports/`。

## 三、设备与插桩测试

日常与里程碑验收统一使用**空白 AVD 模拟器**（替代物理真机），使用模拟服务、假凭据和合成数据：

```powershell
& $adb devices -l
$serial = Read-Host '隔离设备序列号'
& $adb -s $serial shell getprop ro.build.version.sdk
& $adb -s $serial shell getprop ro.product.cpu.abilist
& $adb -s $serial install -r -t app/build/outputs/apk/debug/app-debug.apk
& $adb -s $serial install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner'
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.Phase4IntegrationTest' $runner
& $adb -s $serial shell am instrument -w $runner
```

检查末尾 `OK (N tests)` 与无崩溃日志。

## 四、发布核对与性能对照

正式发布前核对签名、包名、ABI（仅 ARM64）、SHA-256 及 API 26 与新版本设备。已发布 2.x 与 3.0 签名不同，不能覆盖安装。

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

## 五、验收与交接模板

```text
提交 / 版本 / 包名 / APK SHA-256 / 证书摘要：
设备 / API / ABI / 构建方式 / 数据与场景：
安装起点 / 数据保全证据 / JVM、插桩、Release lint 报告：
功能项：步骤 → 预期 → 实际 → 截图或日志路径
性能：基线 → 候选；冷启中位数 ms / 增幅 / PSS KiB / 卡顿帧占比 / 首字 ms
结论：通过项 / 失败项 / 未测项和原因 / 发布阻塞：
```

提交前核对 `git diff --stat` 与 `git diff --cached --check`，契约变化同步更新对应文档。
