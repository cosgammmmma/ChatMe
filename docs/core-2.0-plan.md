# ChatMe Core 2.0 重构方案（从内到外）

> **定位**：给「能够拿到大模型 API 的人」中的普通用户使用的简单手机 AI 助手。拿到手完全不用自定义，填上 API Key 就能解决绝大多数日常问题。

本方案是后续新会话执行的**唯一权威蓝图**。允许破坏性变更；执行顺序严格**从内到外（L0 → L4）**，先把内核边界和默认契约立稳，再往外扩展能力与界面。

## 一、核心原则

1. **保留可靠底座，不推翻已验证的并发与安全地基**
   保留单进程单 `AppDb`、`Admission`、`SessionWrites`、`ReplyRun`、`ReplyStore`、`ModelTransport`、分支父链、三协议 `Api` 及密钥隔离。
2. **坚持「内部插件化」演进**
   插件化不只是让用户安装外部插件，更是为了让开发者**通过独立、可插拔的模块持续完善功能**，避免核心代码膨胀。第一方内置能力默认开启、自动协作；旧版 JSON v1 模板插件（`plugin-api-v1`）**直接移除**，不再背负只能拼文本的旧契约；后续若确有导出格式或快捷动作需求，再基于新能力内核重新设计。
3. **默认开箱即用，按风险分级授权**
   - 纯本地、无副作用、不额外联网的工具（如计算、单位/日期换算、文档解析）：**默认开启、自动执行、无需弹窗**，结果卡片支持按需展开明细。
   - 涉及写文件、删除、对外发送或向未授权第三方发送私人数据的操作：必须先说明影响并取得用户确认。
   - 用户拒绝某次工具调用时，允许模型基于已知信息降级文字回答，不直接终止整轮回复。
4. **路由与高级参数退出核心主路径**
   普通会话只依赖单一 `ModelTarget`。极客路由（`route_modes` / `route_cases`）降级为可选插件模块，仅通过 `ModelResolver` 接缝接入。
5. **内置能力按用户高频优先级推进：B > D > C > A**
   - **B（第一优）**：截图 / 通知 / PDF / DOCX 的信息提取与整理
   - **D（第二优）**：联网搜索 / 网页总结
   - **C（第三优）**：本地计算 / 日期时间 / 清单等轻工具
   - **A（基础）**：日常对话 / 写作 / 翻译

## 二、总体分层架构

```text
L4 交互壳层（UI / 引导 / 系统分享入口）
   ↓ 调用命令与订阅状态
L3 运行时与恢复（AgentLoop / 中断状态 / 备份与配置预设）
   ↓ 编排执行
L2 第一方内置能力插件包（B 文档与截图 / D 联网与网页 / C 本地工具 / A 基础写作与翻译）
   ↓ 统一注册与策略校验
L1 统一能力内核（Capability Registry / Risk Policy / Auto Skill Matcher / ModelResolver）
   ↓ 读写与传输
L0 可靠底座（AppDb / Admission / SessionWrites / ReplyStore / ModelTransport / Api / Keys）
```

## 三、分阶段执行路线（L0 → L4）

### 阶段 L0：底座瘦身与模块归位
**目标**：解除核心逻辑与 UI、路由、旧 JSON 插件的耦合，为能力内核铺路。

1. **移除旧 JSON v1 模板插件**：
   - 删除 `core` 中的 `PluginApiV1.kt`、`Extensions.kt`、`TemplateRenderer.kt` 及对应测试；删除 `app` 中的 `ExtensionHost.kt`、`plugins/`（`PluginManager` / `PluginRegistry` / `PluginStore`）、`ui/PluginScreen.kt`、`ui/ExtensionActions.kt`、`ui/ExtensionDialogs.kt` 及对应测试与 `examples/*.json` 模板样例。
   - 保留消息的基础复制、分享与 Markdown/JSON 导出能力（走原生实现，不再绕道 JSON 模板引擎）。
   - 清理 `SkillAccess`、`ChatViewModel`、`ChatMeApp` 和 `SettingsScreen` 中对 `ExtensionHost` / `PluginState`（如旧安全模式绑定）的依赖。
2. **剥离路由侵入**：
   - 将 `ChatState` 与 `ConversationEntity` 的默认选模收敛为单一 `ModelTarget`（providerId / modelId / effort）。
   - 定义可选接口 `ModelResolver`，默认实现直接返回 `ModelTarget`；极客路由作为独立可选模块实现该接口，不再散落于 `applyCatalogSnapshot`、`withDefaults` 和 `currentSelectionIssue`。
3. **核心逻辑归位**：
   - 将 `ContextBuilder`（当前在 `ui/HostModelService.kt`）、`ChatLogic` 中与 Compose 无关的纯规划函数、以及 `DocumentParser` 从 `ui/` 下沉至独立领域/能力包。
4. **清理默认身份提示**：
   - 替换 `ChatLogic.kt` 中硬编码的 `"你是 meme，当前模型是 ..."`，改为面向小白的清晰助手默认系统提示（支持开发者维护与用户覆盖）。
5. **验证点**：保留并更新 `PackageBoundaryTest`、分支/恢复/并发回归测试；确认 Debug/Release 编译通过且基础聊天与导出无回归。

### 阶段 L1：统一能力内核（Capability Kernel）
**目标**：建立面向内部插件化的统一注册与执行契约，彻底告别多套割裂系统。

1. **统一能力接口**：
   - 每项能力声明：唯一 `id`、`kind`（Tool / Skill / InputProcessor / OptionalExtension）、`riskLevel`（`SAFE_LOCAL` / `READ_NETWORK` / `MUTATING_EXTERNAL`）、`defaultEnabled`、`source`（FirstParty / User）。
   - 插件间不互调；宿主按 `riskLevel` 与当前配置决定是否自动执行、是否需要确认。
2. **工具契约升级（替换当前「默认关 + 强弹窗 + 3 次硬限」）**：
   - `SAFE_LOCAL` 默认开启、自动执行、无需弹窗；失败或被拒绝时返回结构化原因给模型，允许继续完成文字回复。
   - 支持单轮多步执行与只读工具并发（引入可控软预算与总步数上限，替换写死的「每轮 1 次、整条 3 次」）。
3. **Skill 契约升级（替换当前「纯手动勾选 + 拼入 user 消息」）**：
   - 技能说明改走**独立的指令槽（system/developer 或前置上下文块）**，不再篡改最后一条 `user` 消息正文。
   - 增加轻量自动匹配（基于名称、描述、附件类型与用户意图）：开发者内置 Skill 默认自动按需挂载；用户仍可查看本轮挂载了哪些技能，也可显式指定、关闭或自定义 `SKILL.md`。

### 阶段 L2：内置开箱即用能力包（按 B > D > C > A）
**目标**：以「内部插件」方式逐包交付，让普通用户零自定义即可解决绝大多数日常问题。

1. **服务商免配置预设（同步配套）**：
   - 内置预设：**DeepSeek、OpenAI、Anthropic、Gemini、硅基流动、OpenRouter、Ollama / LM Studio（本地）**，同时保留**兼容 OpenAI 协议的第三方自定义 Base URL**。
   - 用户选择预设并填入 API Key 后，**允许自动拉取模型列表并自动选中一个推荐主力模型**（用户随时可切换）。
2. **B（第一优）截图 / 通知 / PDF / DOCX 提取与整理**：
   - 在 `AndroidManifest.xml` 注册 `ACTION_SEND` / `ACTION_SEND_MULTIPLE`（图片、文本、PDF、DOCX），支持从微信、相册、文件管理器直接分享进恰米。
   - 将现有 `DocumentParser`（PDFBox + ML Kit 离线中文 OCR + PdfRenderer + DOCX SAX）升级为**自动决策管线**：有文字层直接提取；扫描件自动走本地 OCR 或在视觉模型下附带页面图；超长文档自动分块/摘要，不要求小白手选 `PdfMode` 或页码范围。
   - 内置自动挂载 Skill：通知/截图提取关键信息与待办清单、PDF/DOCX 摘要与要点整理（区分「原文明确要求」与「AI 补充建议」）。
3. **D（第二优）联网搜索 / 网页总结**：
   - 采用**三层混合方案**（无自建中转服务器）：
     1. 优先透传模型服务商原生联网能力（如 API 支持 web search）。
     2. 内置零配置的本地网页抓取与正文提取工具（仅允许公网 HTTPS，禁止自动重定向与内网地址探测，防 SSRF），支持粘贴/分享 URL 直接总结。
     3. 在高级设置中可选配置轻量搜索 API（如 Tavily / Serper / SearXNG）；未配置时仍可抓取已知链接，不阻塞基础使用。
4. **C（第三优）本地轻工具**：
   - 升级计算器：支持完整四则/括号表达式（精确十进制），替换当前仅支持单次 `a op b` 的实现。
   - 保留并完善单位换算；新增日期/时间/星期/间隔计算、本地清单/待办草稿整理等 `SAFE_LOCAL` 工具。
5. **A（基础）日常对话 / 写作 / 翻译**：
   - 完善内置默认人设与基础写作/润色/翻译/总结自动挂载 Skill。
   - 清理当前仅用于界面展示的 `rhine-design` / `travels-design` 示例作为默认首选的地位，移入可选示例库。

### 阶段 L3：运行时状态、恢复与备份
**目标**：适应手机随时切后台/被杀，保持数据一致与可继续。

1. 为多步工具/文档处理记录可展示的步骤状态（进行中、已完成、失败及原因、可展开查看）。
2. 中断/强停后保留已完成内容与步骤记录，明确区分「已生成/已提取」与「未完成」，重启不自动重发外部请求。
3. 明确备份范围：评估是否将用户自定义 Skill 纳入统一导出/备份（仍严禁包含 API Key）。

### 阶段 L4：交互壳层（UI / 引导）
**目标**：把内核能力包装成极简手机体验。

1. **极简首启引导**：选服务商预设 → 粘贴 API Key → 自动拉模型并选定默认主力 → 直接开聊。
2. **主聊天页减负**：
   - 移除顶部堆砌的工具开关、手动 Skill 按钮等极客控件。
   - 用户直接发话、发图、发文件或从外部 App 分享进来；自动挂载的能力与工具执行过程默认折叠为简洁状态标签，点击可展开核实。
   - 路由、采样参数（Temperature/Top-P）、手动 `SKILL.md` 编辑、自定义搜索 API 等统一收拢至「高级 / 极客设置」。

## 四、后续执行会话的任务切分建议

新开执行会话时，建议按以下顺序每次只推进一个完整切片，避免跨层失控：

1. **Slice 1（L0）**：移除旧 JSON v1 模板插件 + 剥离路由侵入 + 抽离 `ContextBuilder` / `ChatLogic` 纯规划 + 更新默认系统提示 + 跑通 JVM 边界与回归测试。
2. **Slice 2（L1）**：定义统一 Capability/Risk/Skill 契约 + 升级 `ChatPipeline` 工具循环（`SAFE_LOCAL` 自动执行、失败降级）+ Skill 独立指令槽与自动匹配框架。
3. **Slice 3（L2-预设）**：免配置服务商预设 + 填 Key 自动拉取并选中默认模型 + OpenAI 兼容第三方入口。
4. **Slice 4（L2-B）**：`AndroidManifest.xml` 系统分享入口 + `DocumentParser` 自动决策管线 + 截图/通知/文档内置 Skill。
5. **Slice 5（L2-D）**：公网 HTTPS 网页抓取正文提取工具 + 服务商原生联网透传 + 高级设置可选搜索 API。
6. **Slice 6（L2-C & A）**：完整表达式计算器 + 日期/时间工具 + 日常写作/翻译内置 Skill。
7. **Slice 7（L3 & L4）**：步骤状态折叠展示、极简首启引导、主聊天页减负、高级/极客设置归拢与真机验收。

## 五、不可突破的底线

- 密钥绝不进入插件、Prompt、日志或备份。
- 公网请求强制 HTTPS、禁自动重定向，防止本地抓取工具被用作内网探测。
- 单库写准入、恢复互斥、终写不重放、删除先取消等待等既有数据一致性约束不可破坏。
- 每次切片交付必须补充对应 JVM 契约/回归测试及必要的设备验证，确保无静默串写与崩溃。
