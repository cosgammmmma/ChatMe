# Core 1.0 最终独立复核 · Session 13 / 2F-3

**总裁决 B：有条件通过，未达到 §11 的完整验收。** 生产边界和自动化已成立。F3 仍阻止宣布工程完成与正式放行；没有证据要求重做 2B–2E。先补设备与交互性能证据，再决定转段。

起点 `chatme_core@3df3aef`，初始干净。依据 [架构 §4、6–8、11](architecture.md)、[独立评审](architecture-review.md)、[旧验收](core-1.0-acceptance.md)、[写点](core-write-sites.md) 和 [2C 交错记录](core-2c-acceptance.md)，以本轮读码、运行和产物裁决。旧记录保留。

## 实际调用与所有权

```mermaid
flowchart TD
  App[ChatMeApp] --> DB[AppDb / Room 13]
  App --> Keys[Keys]
  App --> Api
  App --> PluginManager --> ExtensionHost
  UI[Compose UI / Root] --> VM[ChatViewModel]
  VM --> ChatRequests -->|PreparedReply| ChatPipeline
  ChatRequests -->|锁内构造| ReplyCreation
  ChatRequests -->|选择、路径、文件预检| DB
  ChatPipeline -->|claim / release| Admission
  DB --> Admission --> ReplyRun
  ChatPipeline -->|create / checkpoint / finish| ReplyStore
  RoomReplyStore -.实现.-> ReplyStore
  RoomReplyStore --> DB
  ReplyCreation --> RoomReplyStore
  VM -->|登记 PendingDraft| Admission
  VM -->|AppDb.draftWrites| DraftWrites --> DB
  RoomReplyStore --> DraftWrites
  ChatRequests --> ModelTransport
  ChatPipeline --> ModelTransport
  ProviderAdapter -.实现.-> ModelTransport
  ProviderAdapter -->|Binding.admit| DB
  ProviderAdapter --> Keys
  ProviderAdapter --> Api
  ChatRequests -->|会话开关与快照| ToolRegistry
  ChatPipeline -->|逐次批准后执行| ToolRegistry
  Api --> ToolProtocol
  UI -->|菜单与预览| ExtensionHost
  UI -->|确认过的消息操作| HostModelService --> ModelTransport
  UI -->|旧设置和备份页面| DB
```

箭头表示调用、持有或数据流。`ChatMeApp.onCreate` 初始化 PDFBox，异步 `recoverStorage` 后开放写入。VM 仍是窗口投影与命令协调者；`ChatRequests` 从窗口选择、路由、Prompt、历史、文件生成计划。普通发送消费草稿，编辑复制引用建兄弟分支，重生复用父问题。发起窗口 scope 持有生成寿命，换会话不会换运行；库级只有一个 active。`SessionWrites` 是该库共享串行点，非每窗口独立写者。页面只提交决定，回复落库由控制器裁决，恢复另走排他事务。工具注册表和模板目录是两条路径。保留设置 CRUD、外观、文件选择、解析、渲染、导出 UI 和分支规划等宿主代码；不把 MCP、主题/渲染器插件、联网或持久后台任务算成本阶段交付。

## 修复复核与阶段矩阵

|阶段|复核结果与边界|
|---|---|
|2A|分支、静态导出、备份、三协议、文件、路由与失败回归随全套执行。`39fedf7` 后直接测试实际逻辑和选中分支快照，未恢复旧 VM 转发。F6 关闭。|
|2B|独立 ID、私有附件、目录 CMP2、静态工具历史及 v2 备份。`ExportBackup:334–340` 拒绝 v1；`AppDb:56–60` 的 Room 12→13 只加 draftDocument，不能据此推导目录和备份向后兼容。|
|2C / F1|`cbefd27`、`b22d740` 增强故障用例，`bd85856` 实施，`f3dd3f8` 记录。`ChatViewModel:378,411,863,897–908` 清除只移除窗口，有限写由库持有，入锁后比对最新行身份。`Admission:62–101` 登记并沿用待交接文件，按修订移除；`DraftWrites:6–25` 提交后确认。`RoomReplyStore:23–47` 核对叶、修订及草稿，在同一事务消费旧盘文、转文件、插消息；`ChatPipeline:98–104` 提交后确认。迟到保存、失败回填、快速草稿、删除及恢复实际用例通过。原孤立阻塞关闭；真实写失败仍应拦恢复，未落盘内存不承诺抗杀。|
|2D / F2|`98a362c` 后 `Binding` 仅服务行、代次和票。`ProviderSettings:45–79` 预检查可读性，入队前在锁和事务中复核原服务、模型和恢复代次；`ModelTransport:18–35` 受信端取密钥，来源检查后 enqueue。模板 `HostModelService:70–110` 只发确认正文并复核目录与调用，刷新复用准入。已入队不能追撤。`29a3f17` 后 `ChatPipelineTest` 用 MemoryStore、替身传输跑生产控制器，检查点、终写失败重试不重发和取消释放均通过。不替换全部 Room；窗口准备闭包和作用域仍来自宿主。F2 按运行边界关闭。|
|2E|第二工具与五示例见下。静态受信实现，不提供进程沙箱。|
|2F / F4|`2170a4b` 的 `PackageBoundaryTest:30–74` 遍历两模块 main Kotlin/Java，命中 ui.ChatPipeline、net.Tools/BuiltInTools/ToolProtocol、运行文件和 LocalTool，冻结 data→net，禁止 net→data、凭据和额外回复写点。四项通过；旧位置盲区关闭，非符号级证明。`3df3aef` 记录与上述生产路径一致。|

## 扩展与模型

`git diff --stat a15ed01 6f20ec2` 仅 Phase4IntegrationTest、TextToolFixture 两个 androidTest 文件，+198/−2。最新代码 `BuiltInTools` 组装 calculator，工具只取校验参数和执行上下文，三协议按定义编码。`ChatPipeline:178–228` 每轮检查来源、运行、注册表、重复 ID 和三轮上限，逐次等待 Approval，执行前复验，下一轮重新准入。Phase4 的 textReplay、拒绝、撤销、执行中取消/改配置、重复和第四次等随全套运行；OpenAI/Anthropic ID、Gemini 临时签名、移除实现后历史重开和 MD/JSON、备份恢复均有契约证据。全 DEX 搜 `repeat_upper` 只在 AndroidTest classes3.dex，Debug、未签名及两版签名 R8 均无。不能由此断言所有未来工具都无副作用。

`PluginManagerTest.officialExamplesSurviveDisabledUpgradeAndUninstall` 逐个读取仓库 translate、quote-followup、plain-text、conversation-template、meeting-notes，安装、实际渲染、禁用、禁用态升级、重启加载、再启用核对更新内容、卸载及最终重载。此次加 `pending` 目录制造写失败，逐个核对原渲染及重载；首次测试夹具误认为临时目录仍在，生产 `PluginStore:134` 已清理，改验不存在后全绿。属 JVM 宿主重载，不等于 Android 文件选择或进程重启。稳定 ID 重排及旧预览失效另有测试。
## 工程门禁与设备范围

Windows 11、JDK 21、SDK 35、Gradle 8.9。`./gradlew.bat --offline --continue :core:test --rerun :app:testDebugUnitTest --rerun :app:assembleDebug :app:assembleDebugAndroidTest :app:assembleRelease :app:lintRelease` 成功，130 任务中 127 up-to-date；补强后重跑 App 单测和 lint，XML Core 18、App 97，零失败/错误/跳过，lint 9 Warning、1 Information、0 Error。另在空构建目录两次完整 Release，见[性能记录](core-1.0-performance.md)。

|当前产物|字节|SHA-256|
|---|---:|---|
|Debug|83108707|`bdc4dd0b7f218a627ad2a759a94bd19e12da82987476e9ca6991ca2e58c70ae9`|
|AndroidTest|909777|`8e1af78e5e1897ef7f6938899bbd3f14da6fd56a6f62b5e36f06e9897fbef59a`|
|未签名 Release|26045639|`7da8224850e136a929ad8a7b5df3642a89f00502df0ef414ac04f96d165d25d3`|

真机 `pm path` 对基包和测试包分别 sha256sum 与构建产物一致。避免 connected 的安装卸载副作用，执行 `adb -d shell am instrument -w app.chatme.coredev.test/androidx.test.runner.AndroidJUnitRunner`，M531DA API 36 arm64 **150/150，80.945 s**。另以已有 Medium_Phone_API_37.0 的只读临时实例、禁快照、SwiftShader，x86_64 安装上述两包，无过滤 **150/150，397.371 s**。唯一用例 **265/265**，第二设备不重复计数。日志本地 `.gradle/s13{,-full,-37,-retest}.log`。API 26 和中间版本无镜像，按所有者选择未下载。API 37 不代表低版本或 ARM 原生性能。
## 签名 R8 与实际交互

同一 M531DA，测试证书、哈希、构建成本及性能原始数据见[性能报告](core-1.0-performance.md)。首次安装旧包 USER_RESTRICTED，经用户确认重试成功。`adb -d install --no-incremental -r` 同测试 ID 同证书、同版本号覆盖，设备端候选 sha256sum 与签后 APK 一致。冷启 208 ms，看到旧 `S13-long` 末叶 #499、模型、代码和 S13 草稿；插件页却报无法读写，重试不恢复（下表 P2）。记录后仅清除本轮新建的 `.coredev.perf` 合成数据，干净冷启 203 ms。以上首启不纳入样本。不是递增版本正式升级。未触碰正式包或真实密钥。

以下为签名候选实际页面，ADB 输入与 UIAutomator 语义树检查，手机所有者配合文件选择、旋转和后台切换；非 JVM 推断。服务 `http://127.0.0.1:11434/v1` 经 adb reverse 至本机模拟，结束已移除映射并关闭服务。

|场景|观察与限制|
|---|---|
|全关|默认外观、禁用全部内置模板、无外部、计算器关；无消息操作菜单。系统选择 S13long.json 恢复服务、模型和 500 条单链；重新启动仍打开末叶和非空草稿。服务通过合成备份配置，后在服务页核对并保存刷新 1 个模型，模型选择器点 mock。非从零键入地址。|
|聊天与分支|快速新建、S13 发送、完整 60 片；编辑为 S1377 得问题 2/2，再生成得回复 2/2，切回 1/2 再切回 2/2；强停再开仍为 S1377 和两个 2/2。搜索 1377 命中正文。MD/JSON 经系统保存 302/927 B，均读到 S1377。全关 fast/slow 请求均无 tools。|
|运行与进程|慢流 222 已有部分正文，切到 S13 再回来仍在回复，显式停止显示已停止。重生后有正文时 `am force-stop app.chatme.coredev.perf`，新进程保留部分检查点并显示“回复中断 · 此轮不会进入后续请求”；333 生成中删除从历史消失。重启没有重复聊天 POST，模型列表 GET 单列。确为系统强停，非模拟低内存回收。|
|附件|首次选择器横竖切换后未见附件，不能记通过。第二次未转屏，草稿 444 添加 S13.pdf 6258 B，识别单页无文字层、预览、选第 1 页图片模式，应用生成 1 图，强停重启后模式、预览和草稿仍在，移除后发送。覆盖 PDFBox 初始化/识别、PDF 页面图和界面字体；未独立核对 OCR、相册和全部字体。|
|工具单独开启|444 的计算器 6×7 逐次弹窗，允许一次后服务收到 role=tool 内容 42，页面显示静态轨迹和答案；再次重生点停止，第三次等批时强停，重启为中断、工具关、无自动执行或回传，切回 1/3 仍显示 42。含块公式回答可打开，无崩溃；语义树不能证明 JNI 实际绘制成功，RaTeX 直接渲染仅 Debug 插桩确认。|
|备份|全关时用合成 v2 输入恢复；后含工具历史导出全部无密钥备份，解析 v2、4 会话、512 消息、includesKeys=false。未在 R8 再导入这份输出；完整往返有插桩。|
|五示例|两版均由用户经真实选择器逐项导入，核对五 ID 开、两内置关。候选旋转、Home、最近任务返回由用户确认，未跟踪 Activity 实例。11 次冷启后逐个点开，翻译/引用含 #499，纯文本、阅读笔记、会议记录各含 500 条上下文预览。禁用全部后核对开关及重启无消息操作。未逐个完成 UI 更新、卸载或故障注入；这些是宿主测试。|

## §11 完成判定

|必要项|结论|
|---|---|
|可选全关基础产品|主要路径实机成立；附件旋转交错待复验。|
|可替换控制器与存储、无原始凭据|满足回复范围；旧设置和模板仍依赖宿主，非全应用独立。|
|三协议、两来源、异常与第二工具|自动化通过，真机 R8 仅本地 OpenAI 兼容协议，授权时模型变更、恢复期间旧回调、VM 清除和孤儿清理主要靠插桩。|
|五示例和静态历史|宿主完整，选择器和真实预览通过，页面全生命周期证据部分。|
|§8 自动化、隔离、签名与性能|自动化通过，签名测试包可运行；版本、资源、交互性能缺口未关闭。|

## 剩余问题及建议

未复现 P0。每行依次列复现/依据、影响、处理及阻断范围。

|级别|复现和依据|影响与建议|阻断|
|---|---|---|---|
|P1 F3 设备|仅 API 36 ARM 与 37 AVD；R8 公式语义树无可验证字形，旧操作、孤儿清理等仅集成证据|不能证实 API 26、中间系统、实际 JNI/字体及完整生命周期。补两版隔离设备、视觉或渲染探针、旧回调和文件复核|完整验收|
|P1 F3 性能|重放 perf-s13；冷启、滚动有数据，首个可输入、客户端首片和屏幕首字缺时标|不能排除交互等待。两版同条件加外部输入/画面时间线和测试专用接收时间戳后复测|完整验收|
|P1 待定附件交错|空快速会话打开选择器，横竖旋转后选 PDF，返回未见附件；带 444 草稿不转屏成功。两条件不同，未证明缺陷|可能需重选。固定同一会话分别转屏/不转，对照 picker result、会话代次和预期失效提示；不得先改写入逻辑|该场景签收|
|P2 旧目录提示|旧版装五项后覆盖；`PluginStore:28–29` 拒绝 catalog.v1，PluginManager 归为存储问题，重试仍失败|设计已选择独立新起点；提示应区分不支持格式与空间不足。若改回同 ID 分发须先定迁移/保全方案|不阻断独立 Core；阻断按此路径对外升级|
|P2 F4/F5|词法门禁依赖文件名和标识符；`ChatPipeline:156–169` 快照及窗口投影仍复制文本/状态|改名或新写点同步补规则；仅在可重复掉帧和分配剖析吻合后改投影|否|
|P3|`ContextBuilder` 位于 HostModelService，聊天也用；定位需跨文件|下次改预算时按职责整理，不新建服务|否|

## 价值与最终裁决

核心实现达到最初的“有边界的宿主”目标。新增同类纯工具只需理解 LocalTool、参数校验、静态组装、开关和契约测试，不必读 Room、VM 或改协议；新增两类 v1 模板只需 manifest、窄快照与模板约束。新增供应商仍要改 Api 的种类、认证、列表、流解析、ToolProtocol 声明和回填、设置入口、相关展示与契约测试；统一的是单轮准入与传输，不是供应商热插拔。窗口路由、模型配置、文件和界面仍具体耦合，稳定写者、授权和恢复互斥有真实故障依据，未发现需拆掉的大型新管理器或严重过度设计。对个人借助 AI 维护，约 5.6% 生产行增量换来可替换运行测试、第二工具零生产差异和跨页面数据保护，收益值得；前提是保留交错回归与写点清单。无需再开大重构，先做有限补验，暂不正式转第三阶段。

|维度|裁决|
|---|---|
|A 生产代码实施|当前设计范围已实施；附件现象待定性。|
|B 核心架构目标|达成，限受信内部扩展与单进程。|
|C 自动化工程|通过，265 个唯一用例，双设备复跑插桩。|
|D 真机及设备|部分通过，未完成。|
|E 性能|可比启动和滚动未见明显回退，完整性能验收未通过。|
|F Core 1.0 整体|未完成；以上 P1 证据关闭后重新签收。|
|G 正式发布|不满足；无正式签名、正式 ID 递增版本升级与完整设备证据。|
