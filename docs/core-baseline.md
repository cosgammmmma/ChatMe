# ChatMe 重构前功能与测试基线｜Session 3 · 2026-12-14

本轮起点 `chatme_core` 分支 `2fe2ed6`，源码 v2.2.1 / 17，Room v12。这里记录当前实现的自动化证据；[逐版复核](version-checks.md)仅作历史对照，[设计 §11](architecture.md)描述后续目标。没有删改测试、设置过滤器或放宽超时。

## 实测环境与复现

Windows、Temurin JDK 21.0.13.1、仓库 Gradle 8.9 wrapper、SDK 35、Build Tools 34.0.0。`JAVA_HOME` 已配置，SDK 在本机默认目录；仅为进程设置 `ANDROID_HOME`，使用本地依赖缓存。

```powershell
$env:ANDROID_HOME="$env:LOCALAPPDATA\Android\Sdk"
.\gradlew.bat --offline --continue :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease --console=plain
```

| 项目 | 结果与证据 |
|---|---|
| `:core:test` | 18/18，3 类；`core/build/test-results/test/TEST-*.xml` |
| `:app:testDebugUnitTest` | 77/77，13 类；`app/build/test-results/testDebugUnitTest/TEST-*.xml`。两组均为 0 失败、0 错误、0 跳过 |
| Debug / AndroidTest | APK 生成，分别为 82,859,135 / 728,728 字节 |
| Android 插桩 | 两个 APK 安装成功，API 37 独立模拟器全套 10 类，首次运行 `OK (86 tests)`，113.988 秒。连同 JVM 合计 181/181 通过 |
| Release | R8 和资源裁剪通过，`app-release-unsigned.apk` 25,996,467 字节。整组 Gradle 任务成功，130 项执行，5 分 24 秒 |
| `:app:lintRelease` | `app/build/reports/lint-results-release.txt`：0 错误、9 警告；XML 另有 1 条信息。历史为 15 警告，未核对环境和规则差异，不据此判断修复了 6 项 |

构建日志另有 Gradle 回环通信 `MessageIOException: Unexpected type tag 97`（原因未定）及 `Tools.kt:32,39` 的 Kotlin data class `copy` 可见性预警。前者与测试断言分列，后者在升级 Kotlin 前复查。

首次 `adb devices` 无连接。独立临时 AVD 目录新建 `ChatMeS3`（API 37、Google Play x86_64、SwiftShader、禁用快照），核对 `ro.boot.qemu.avd_name` 及启动完成，再将 Debug 与测试 APK 依次 `adb -s emulator-5576 install -t`。仅在该新设备执行以下命令，使用测试库、合成文件和本地模拟服务；复测时替换为经核对的专用序列号。

```text
adb -s emulator-5576 shell am instrument -w app.chatme.test/androidx.test.runner.AndroidJUnitRunner
```

## 测试清单与去留

来源：[core JVM](../core/src/test/)、[app JVM](../app/src/test/)、[设备](../app/src/androidTest/)。括号是类内现有用例数，类只列一次，按主要意图分组。混合用例按断言处理，下两类的局部调整不重复计数。旧兼容测试此次照跑，未来仅在对应支持范围退出且替代保护到位时撤下。

| 主类 | JVM | 插桩 | 应保留的回归判据 |
|---|---|---|---|
| 核心业务行为 | CoreTest(5)、ExtensionsTest(6)、PluginApiV1Test(7)、ChatLogicTest(13)、ProviderInputTest(2)、Phase2SettingsTest(5) | ChatViewModelTest(35)、Phase4IntegrationTest(11) | 选模、路由、Prompt 优先级、上下文去重、草稿首发、重试、翻译只发确认正文、模板范围、计算器拒绝/停止不回传、第四次拦截 |
| 核心业务行为 | MarkdownParserTest(8)、AttachmentContentTest(3)、DocumentParserTest(4) | DocumentIntegrationTest(5)、TravelsAppearanceTest(3) | Markdown/公式、文本编码、DOCX 和 PDF 选区、离线 OCR、视觉限制、异常文件拒绝、主题对比度及自定义设置保留 |
| 数据一致性 | BranchTreeTest(5)、ExportBackupTest(4)、BackupIntegrityTest(3)、ConversationExportTest(2)、ExtensionActionsTest(4) | Phase5BranchIntegrationTest(4)、BackupRecoveryTest(4)、Phase2DataTest(12) | 父链与切叶、编辑保留原枝、共享附件最后引用、导出范围、预览失效、无密钥往返、跨会话冲突整笔回滚、配置与密钥失败补偿 |
| 运行稳定性 | ApiTest(20)、PluginManagerTest(4) | PickedTest(5)、PluginRecoveryTest(1) | 三协议模拟流及工具配对也是业务契约；保留超时、取消、截断、重定向防护、文件清理、目录写失败重试、安全暂停和卸载持久性。另保留上组中的断流检查点、长链和 UI 节流 |
| 旧版本兼容 | 见下列方法 | MigrationTest(6) | 不再强制旧库逐代升级。若移除对应迁移，换成新库创建、重开、引用及检查点保全、不支持代际拒写、支持版本升级测试 |
| 与旧实现过度绑定 | 见下列断言 | 见下列断言 | 接线变动时改测试入口或故障注入方式，保留用户可观察的结果 |

### 替换边界

- **旧格式**：`BackupIntegrityTest.legacyV1WithoutOptionalFieldsStillLoads` 与 `BackupRecoveryTest.restoreLegacyV1WithoutOptionalFieldsIntoRoom` 在退出 v1 后改验不支持版本拒绝且零写入、新版可选字段语义及真实 Room 恢复。非法隐藏分支、长链、草稿/原件保护与冲突回滚继续独立验证。取消的是原计划新增的 `catalog.v1` 字节夹具，现有测试未因此移除。
- **实现绑定**：`ConversationExportTest.matchesLegacyFormatWithoutCrossingBranchOrReadingDraft` 用生产格式函数生成期望，无法独立发现双方共有错误。2A-1 补直接内容断言，保留 MIME、文件名、会话检查与旁支隔离。`ExportBackupTest` 中 v1 常量及计算器 JSON 在 2B 换成支持版样本，仍检查结果、用量和字段白名单。
- **目录与加载**：`PluginManagerTest` 硬编码 `pending/loading/catalog.v1`、翻转末字节及固定内置数量；`PluginRecoveryTest` 模拟阻塞写。2B 将布局细节放在存储层测试，管理器断言按 ID 的活动集合、失败后提交内容不变与重启结果。2E 将 `Phase4IntegrationTest` 的默认就绪假设改为显式加载，补未就绪拒绝。
- **不能按名称删**：`PluginApiV1Test` 的真实教程、示例、非法输入及更新测试是当前契约；若改 API，文档和样本同步换版。`ApiTest` 的 OpenAI 兼容是服务协议。计算器精度、授权和调用配对属于业务，与旧记录布局无关。

## 基线能说明什么

上述用例不证明双 VM 争用、事务提交瞬间取消、恢复与旁路写竞争、同 ID 较新终态保护、草稿页码重启后发送范围或停用与副作用同时发生已解决。按[原评审 §3](architecture-review.md)在对应切片补可控反例。出现失败先记录用例、阶段、断言及环境，再定向复现并复跑受影响集合；只有明确退出的契约才调整期望。

未覆盖 ARM64 真机、签名发布安装、线上模型、人工全流程和性能对照。下一次从[2A-1](architecture.md)的双枝同题样本开始：同一输入下，导出只见选中路径，备份能还原两个分支。
