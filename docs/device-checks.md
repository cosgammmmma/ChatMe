# ChatMe 设备验收与性能基准

此页列出测试步骤。每次验收单独保存设备信息、安装包 SHA-256、签名证书摘要、版本、操作结果和测量文件。没有设备实测数据的项目标记为“待测”。

## 构建及放行

1. 记录提交、版本名和递增的 versionCode。JDK 21 下运行 `.\gradlew.bat :core:test :app:testDebugUnitTest :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease`。保存测试结果和 Lint 报告。
2. 全 ABI Debug 供模拟器测试。用历史分发包相同的签名在本地签署 `app/build/outputs/apk/release/app-release-unsigned.apk`，输出至 `dist/ChatMe-v<版本>-arm64-r8.apk`。用 `aapt dump badging` 确认 `app.chatme`、版本及 ABI；用 `apksigner verify --print-certs` 对照实际旧包。签名材料不入库。
3. 完成下列覆盖安装、恢复、插件及性能检查；外部开发者只拿开发指南与 APK，独立编写、安装和更新插件并记录结果。未测、失败与设备限制分别登记，不能用重新构建的旧包代替实际分发包。
4. 每次改变 APK 都要重算哈希并复核受影响项目。通过模拟器验收和路线图硬性条件后再发布，并在版本记录附上包哈希、签名摘要和测试环境。

## 设备与安装

使用专用测试机和虚构数据。工具会反复强制停止 ChatMe，未写盘的输入可能丢失。请先结束发送、导入、恢复等操作。用 PowerShell 7 进入仓库根目录，把 Android SDK 的 platform-tools 和 build-tools 对应版本放进 PATH。

```powershell
adb devices -l
$serial = '在此填入测试机序列号'
adb -s $serial shell getprop ro.product.cpu.abilist
adb -s $serial shell getprop ro.build.version.sdk
$apk = '在此填入已签名 APK 路径'
Get-FileHash $apk -Algorithm SHA256
apksigner verify --print-certs $apk
adb -s $serial install -r $apk
```

先将 `$apk` 设为已签名 APK 的路径。覆盖安装前逐个核对 app.chatme、签名一致、versionCode 递增。若签名不符，记录为升级阻塞，保留原安装和数据。逐版升级、跨版升级与备份恢复各用独立测试设备或预先保存的模拟器快照。

- 兼容性覆盖 Android 8.0 / API 26、Android 11 / API 30、Android 15 / API 35，以及可用的新系统。不同 ABI 的模拟器使用对应的全 ABI 构建。
- 使用支持 arm64-v8a 的模拟器运行开启 R8 的已签名 Release，复核启动、网络、文件选择器、OCR、Markdown、公式与分支切换。记录模拟器架构和应用实际 ABI；转译环境的性能仅用于同环境对比。
- 单独的干净测试设备运行 `.\gradlew.bat :core:test :app:testDebugUnitTest :app:connectedDebugAndroidTest`。设备测试会安装调试包，并可能清理测试数据。核对 MigrationTest、Phase2DataTest、ChatViewModelTest、Phase4IntegrationTest 和 Phase5BranchIntegrationTest 的报告。

## 数据与回归

1. 在 v1.7.1 建立 A、B 两个会话。A 中附加图片和文本，编辑第一条问题产生左右两个分支，并在右分支重新生成一次。给各分支写入不同的标识词。B 留下草稿和附件。新增两条提示词和一条含两个情况的路由模式。记录各分支消息数量、当前叶节点、附件名、模型和路由，保存 Markdown、JSON 与无密钥备份。
2. 分别走 v1.7.1 → v2.0 和 v1.7.1 → v1.8 → v1.9 → v2.0。每次覆盖后立即逐项核对上一步的数据，检查原服务仍可用、历史搜索能命中非活跃分支、草稿和本地附件仍可打开。导出当前分支，Markdown 与原文一致，JSON 只忽略导出时间，两种格式都应排除旁支。
3. 在空白安装恢复旧备份，复核服务、模型、提示词、路由和全部对话分支。v1.7.1 备份不含密钥、草稿正文和附件原文件，不能据此恢复这些内容。检查缺失提示，验证重新添加可用文件后能正常发送。用截断备份测试失败后的数据完整性。
4. 对已写入的带附件草稿和正在长时间流式回复的会话，分别执行 `adb -s $serial shell am force-stop app.chatme`，再用 `adb -s $serial shell am start -W -n app.chatme/.MainActivity` 重启。检查已保存的草稿与附件、回复检查点和中断状态。不得永久停留在发送中。记录最后一次写盘后的损失范围。
5. 用受控测试服务模拟发送前断网、首个分块后断网、超时、HTTP 429 和 500。恢复网络后主动重试，核对可见错误、消息顺序、重复请求、附件与回复归属。分别测试普通发送、编辑、重新生成、用户停止和切换会话。持续推送小分块，核对完整正文与推理内容并检查滚动。
6. v1.9 验证 TXT 导出和引用追问。v2.0 在同一 APK 内安装两类外部插件，验证重启、关闭、失败更新、卸载、安全模式和全部禁用。预览后取消、切换会话或修改草稿，确认不会误写或清空输入。禁用后检查菜单和基础聊天。

## 冷启动、内存和渲染

同一设备和系统版本上使用相同签名、ABI 和优化方式。固定屏幕方向、刷新率、动画设置、电源模式、背景负载与测试数据。保持亮屏解锁，消除弹窗，避免过热。v2.0 测量时先禁用全部外部插件。示例把结果放在构建目录。

```powershell
New-Item -ItemType Directory -Force build/bench
# v1.7.1 基线
./tools/Measure-ChatMe.ps1 -Package app.chatme.coredev.perf -Serial $serial -OutFile build/bench/171.json
# 覆盖升级后，在相同条件下逐版测量，每次指定新文件名
./tools/Measure-ChatMe.ps1 -Package app.chatme.coredev.perf -Serial $serial -OutFile build/bench/200.json -Baseline build/bench/171.json
```

默认先丢弃一次启动，再采集 11 次进程冷启动。每次读取 `am start -S -W` 的 TotalTime，等待 3 秒后检查窗口焦点，再采集进程总 PSS（KiB）与 gfxinfo 首屏累计帧数、卡顿帧数。报告保留所有样本、各项中位数和比较结果。冷启动口径不包含升级首启迁移，也不表示所有数据均已加载。缺失计数、系统弹窗抢占焦点或异常启动会中止采集。脚本核对系统构建指纹、场景名、次数和等待时长，测试者还需核对设备和数据是否相同。按主题分别设置 `-Scenario empty-DEFAULT`、`empty-TERMINAL`、`empty-TRAVELS` 和 `empty-RHINE`，测量前在应用中手动切换至对应主题。

冷启动增幅 = (候选版中位数 ÷ 基线中位数 − 1) × 100%。超过 10% 会保留报告并报错。若需分析波动，可用 `-Runs 21 -SettleSeconds 5` 重新采集两组，保留原记录。

长对话场景另存为 `-Scenario long-500`。使用相同的 500 条可见消息，包含代码块、表格、公式和附件。在该会话保留最近一份非空草稿，重启确认能自动打开。另测滚动时先执行 `adb -s $serial shell dumpsys gfxinfo app.chatme reset`，在 30 秒内往返滑动 10 次，再分别执行 `adb -s $serial shell dumpsys gfxinfo app.chatme` 和 `adb -s $serial shell dumpsys meminfo app.chatme`，记录帧总数、卡顿帧占比、可用的帧耗时百分位和 PSS。重复三次并保存原始记录。

| 版本与设备 | 场景 | 功能回归 | 启动中位数 ms | 增幅 | PSS 中位数 KiB | 首屏卡顿帧占比中位数 | 滚动与异常记录 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 待填写 | empty / long-500 | 待测 | — | — | — | — | — |
