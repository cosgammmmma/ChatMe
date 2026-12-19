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
| 文档 | `git diff --check`，核链接、符号和命令；Kotlin 片段提取到测试源集执行后移除；JSON 教程跑 `PluginApiV1Test` | 复制即可使用，示例与预期一致 |
| [技能中心](skill-center.md) | `SkillFormatTest`、`SkillManagerTest`、`SkillSelectionTest`、`SkillIntegrationTest` | 导入、停用、预算、一次性选择、独立试用、原消息与分支不变 |
| 独立模板 / 官方示例 | [分发前自测](plugin-api-v1.md#分发前自测)；官方再跑 Core 全套、`PluginManagerTest` | 取消、分支、升级、禁用、重启、AI 另确认 |
| 模板宿主 | `ExtensionsTest`、`PluginApiV1Test`、`PluginManagerTest`、`ExtensionActionsTest`、`PluginRecoveryTest`；AI 加 `Phase4IntegrationTest` | 保存失败、旧预览失效、安全模式 |
| 本地工具 | 新工具测试、`UnitConverterTest`、`ApiTest`、`ChatLogicTest`、`PackageBoundaryTest`、`Phase4IntegrationTest`；历史加 `BackupIntegrityTest` | [工具验收用例](internal-plugin-guide.md#验收用例) |
| 模型、协议和传输 | `ChatLogicTest`、`ApiTest`、`ChatPipelineTest`、`Phase4IntegrationTest`；凭据和列表再加 `ProviderInputTest`、`Phase2DataTest` | 路径、预算、取消、配置失效；同时覆盖聊天和模板 AI |
| 数据库 | `Phase2DataTest`、`BackupRecoveryTest`；结构变化加 `MigrationTest` 和导出 schema | 旧行保全、事务回滚、迟到写不复活 |
| 会话、回复、分支 | `BranchTreeTest`、`ChatViewModelTest`、`Phase5BranchIntegrationTest`；管线加 `ChatPipelineTest`，导出加 `ConversationExportTest`、`ExportBackupTest` | 编辑、重生、删子树、切换、停止、终写失败不重发 |
| 草稿、附件 | `ChatViewModelTest`、`RestorePageTest`；文件加 `PickedTest`、`DocumentIntegrationTest`、`Phase5BranchIntegrationTest`，解析加 `DocumentParserTest`、`AttachmentContentTest` | 输入、回填、最后引用、重建及同文件旋转对照 |
| [会话设置](core-api.md#新增会话级设置)、恢复 | `Phase2SettingsTest`、`Phase2DataTest`、`RestorePageTest`；会话加 `ChatViewModelTest`；备份加 `BackupIntegrityTest`、`BackupRecoveryTest` | 默认值、重开、跨恢复旧回调、冲突和合并 |
| UI、主题、资源 | Debug 构建和实际操作；主题 `TravelsAppearanceTest`，Markdown `MarkdownParserTest`；资源和裁剪加 Release、lint、签名 R8 实显 | 深浅色、返回、旋转、字体、图片、公式 |
| 构建或依赖 | 两模块 JVM、Debug 和测试 APK、Release R8、Release lint；影响运行加设备启动及相关插桩 | ABI、依赖方向、裁剪和启动 |

跨层、写点、所有权或相关文件改名加 `PackageBoundaryTest`，人工复核别名和间接依赖。共享影响难界定时跑全套 JVM 和相关设备套件。

## JVM 与构建命令

按需选一行执行。`--rerun` 强制本轮执行，特别适合只改 JSON 或文档的场景。

```powershell
# 模板教程和官方示例
.\gradlew.bat :core:test --rerun :app:testDebugUnitTest --tests app.chatme.plugins.PluginManagerTest --rerun
# 已注册工具与边界；另加新工具的 --tests 过滤器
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

`-r` 会覆盖安装。核对设备、已有数据归属、两包的实际 ID 和签名，确认来自同一轮 Debug 构建后逐条安装，均返回 `Success` 再运行。工作树不隔离设备数据。

```powershell
& $adb -s $serial install -r -t app/build/outputs/apk/debug/app-debug.apk
& $adb -s $serial install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner'
# 选方法、类或全套之一
& $adb -s $serial shell am instrument -w -e class 'app.chatme.ui.Phase4IntegrationTest#textOpenAi' $runner
& $adb -s $serial shell am instrument -w -e class app.chatme.ui.Phase4IntegrationTest $runner
& $adb -s $serial shell am instrument -w $runner
```

检查过滤条件、崩溃信息和末尾 `OK (N tests)`。`connectedDebugAndroidTest` 会自动安装或卸载，仅限所有连接目标都可丢弃时使用。旋转、后台、进程死亡和渲染见下方[安装前核对](#安装前核对)至[复制验收记录](#复制验收记录)。

## 设备回归、性能对照与发布验收

功能开发按[验证矩阵](#验证矩阵)选行；正式发布逐项记录。只在明确可写的专用设备使用合成数据，保留原始日志、截图和测量报告。

## 安装前核对

沿用本文开头的 PowerShell 环境和 `$serial`。Debug / 插桩用 `app.chatme.coredev`；正式候选是签名后的 `app.chatme`，仅 ARM64。两者分开验收。

```powershell
$apk = Read-Host '已签名候选 APK 完整路径'
$bt = "$env:ANDROID_HOME\build-tools\34.0.0"
Get-FileHash -LiteralPath $apk -Algorithm SHA256
& "$bt\aapt.exe" dump badging $apk | Select-String 'package:|sdkVersion:|native-code:'
& "$bt\apksigner.bat" verify --print-certs $apk
& $adb -s $serial shell pm path app.chatme
```

| 起点 | 操作与通过条件 |
|---|---|
| 空白 ARM64 设备 | 确认目标包不存在，再用 `& $adb -s $serial install $apk`。核对安装、图标、启动和设置 |
| 已发布 2.x | **签名不同，不能覆盖。** 保留旧安装与数据，记录不兼容和用户提示，不以卸载重装代替升级。v1 备份和旧 `catalog.v1` 不受支持 |
| 后续同签名版本 | 取实际分发旧包重复核对 ID、证书和 versionCode。仅在同 ID、同签名、版本号递增的专用机上执行 `& $adb -s $serial install -r $apk`，核对升级前后数据。无合适旧包就标明未验证 |

覆盖 API 26、中间版本（如 30）、35 和可用的新系统。记录系统与实际 ABI。模拟器适合交错测试；x86_64 或转译环境不能证明 ARM64 真机性能。测试签名、同版本覆盖和合成数据不作为正式升级与真实数据保全证据。

## 功能回归

准备 A、B 两个会话。A 加图片和文本，编辑首问产生两个分支，各写不同标记，再重生一次。B 留草稿和附件。配置两个提示和一条含两种情况的路由，记录当前叶、消息数、附件名和所选模型。

| 操作 | 预期 |
|---|---|
| 切分支、重开、搜索、导出 MD / JSON | 叶与消息顺序一致；能搜到旁支，导出不含旁支 |
| 分别选同一文件和图片，对照不旋转、选择器内旋转、切会话后返回 | 页面重建后仍归原会话；无重复导入、串写和草稿丢失 |
| 模拟断网、首片后断流、超时、429、500；切换、停止、主动重试 | 错误可见，终写重试不重新发请求；切换不转移生成，停止只命中原运行 |
| 已保存草稿、流式中途分别强停测试包并重启 | 已提交输入与附件保留，回复从检查点显示中断，不自动重发，记录未写盘范围 |
| 导出 v2，在空白环境恢复，再测冲突、取消、截断和旧格式 | 所选会话全部分支及全局配置正确；不覆盖本机草稿。密钥、原件、插件需另行配置。取消或失败无部分写入 |
| 执行[模板自测](plugin-api-v1.md#分发前自测)与[工具验收](internal-plugin-guide.md#验收用例) | 同一 APK 安装两类模板；外部安全模式、全部关闭和移除后基础聊天仍可用 |
| 签名 R8 真机切主题、打开长消息、文件、扫描 PDF | 深浅色下图标、字体、Markdown、公式、OCR、附件和分支可用，保存实显截图 |

## 性能对照

使用 [Measure-ChatMe.ps1](../tools/Measure-ChatMe.ps1)。脚本反复强停测试包，只接受 `app.chatme.coredev` 或 `app.chatme.coredev.perf`。固定设备、系统、ABI、签名、构建方式、数据、主题、插件开关、方向、刷新率和电源状态。保持亮屏解锁，完成首次启动后再测。

```powershell
$env:Path = "$env:ANDROID_HOME\platform-tools;$env:Path"
$pkg = 'app.chatme.coredev'
$scenario = 'empty-DEFAULT'
$out = 'build/bench/' + (Get-Date -Format yyyyMMdd-HHmmss)
New-Item -ItemType Directory -Path $out -Force
.\tools\Measure-ChatMe.ps1 -Package $pkg -Serial $serial -Scenario $scenario -OutFile "$out/base.json"
```

安装候选开发包，复原相同场景。在同一窗口执行下行，沿用上一步参数。场景名只是标签，不能自动切换主题或填充会话。

```powershell
.\tools\Measure-ChatMe.ps1 -Package $pkg -Serial $serial -Scenario $scenario -OutFile "$out/candidate.json" -Baseline "$out/base.json"
```

- **冷启动**：丢弃首次，默认测 11 次，启动后等 3 秒采 PSS 和帧计数。比较 `TotalTime` 中位数，增幅超过 10% 会保存报告并报错。波动大时换输出目录，两组都用 `-Runs 21 -SettleSeconds 5`。
- **长会话**：改用 `long-500`，固定 500 条可见消息，含代码、表格、公式和附件，重启确认打开同一会话。执行 `& $adb -s $serial shell dumpsys gfxinfo $pkg reset`，30 秒内往返滑动 10 次，再采 `gfxinfo` 和 `meminfo`，各版本重复三次。
- **流式体验**：固定模拟服务、分块内容、间隔和模型。分别记录点击发送、客户端收到首片、屏幕首字的时间；首次可输入也单独测。没有对应观测点就记待测，不能拿冷启动或服务端时间替代。

## 复制验收记录

```text
提交 / 版本 / 包名 / APK SHA-256 / 证书摘要：
设备 / API / ABI / 构建方式 / 数据与场景：
安装起点 / 数据保全证据 / JVM、插桩、Release lint 报告：
功能项：步骤 → 预期 → 实际 → 截图或日志路径
性能：基线 → 候选；冷启中位数 ms / 增幅 / PSS KiB / 卡顿帧占比 / 首字 ms
结论：通过项 / 失败项 / 未测项和原因 / 发布阻塞：
```

候选包变化后重算哈希并复核受影响项目。构建成功、历史验收或开发包测试不能替代正式包验收。

## 提交与交接

核对 `git diff --stat`，仅暂存任务路径，检查 `git diff --cached --check` 和暂存内容。契约变化同改对应指南，用 `git grep` 核旧符号和过滤器。按[任务单](../AGENTS.md#交付与任务单)记录实际结果，不重复统计定向和全套测试。
