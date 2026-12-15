# 设备回归、性能对照与发布验收

功能开发按[验证矩阵](development-guide.md#验证矩阵)选行；正式发布逐项记录。只在明确可写的专用设备使用合成数据，保留原始日志、截图和测量报告。

## 安装前核对

先按[开发指南](development-guide.md)准备 PowerShell 环境和 `$serial`。Debug / 插桩用 `app.chatme.coredev`；正式候选是签名后的 `app.chatme`，仅 ARM64。两者分开验收。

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
