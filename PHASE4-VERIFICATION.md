# 阶段 4：聊天展示与管理验证记录

日期：2026-12-11。基于 v1.3（阶段 3）完成阶段 4 本地实现与自动化验证，已按用户要求打包发布为 GitHub **v1.4**（应用版本 `1.4.0` / `versionCode 5`，调试签名，APK：`dist/ChatMe-v1.4.apk`）。**真实供应商接口（含真实推理模型）、实体手机与正式签名仍未验收。**

## 方案选型、版本、许可证与限制

| 能力 | 选用方案 | 版本 / 许可证 | 体积与依赖影响 | 选型说明 | 已知限制 |
| --- | --- | --- | --- | --- | --- |
| Markdown AST 解析 | `org.commonmark:commonmark` + `commonmark-ext-gfm-tables` + `commonmark-ext-gfm-strikethrough` | `0.24.0` / BSD-2-Clause | ~250 KB 纯 Java，无 Kotlin 元数据版本冲突 | 成熟、严格按 CommonMark/GFM 解析；AST 节点明确区分 `HtmlBlock`/`HtmlInline`/`Image`，便于零 HTML/脚本执行 | 不执行 HTML/脚本，不自动拉取回复中的远程图片 URL（按纯文本展示） |
| 代码语法高亮 | `dev.snipme:highlights` | `1.0.0` / Apache-2.0 | 纯 Kotlin 词法定位器，兼容当前 Kotlin `2.0.21`（`1.1.0` 目标为 Kotlin `2.2` 未采用） | 轻量无 WebView；覆盖 Kotlin/Java/Python/JS/TS/C/C++/C#/Rust/Go/Shell 等 18 种语言 | 单代码块超过 `20,000` 字符或 `400` 行时自动跳过语法着色（降级为等宽纯文本 + 横向滚动），仍支持完整准确复制 |
| 数学公式渲染（行内 `$...$` 与块级 `$$...$$`） | `io.github.erweixin:ratex-android`（RaTeX） | `0.1.16` / MIT | AAR 4.0 MiB（内置 KaTeX 19 套 TTF 字体与 `arm64-v8a`/`armeabi-v7a`/`x86_64` 原生 `libratex_ffi.so`）；通用调试 APK 由 `69.49 MiB` 增至 **`78.87 MiB`（82,705,607 字节）** | 原生 Rust + Android Canvas + KaTeX 字体，无 WebView、无 JS、兼容 Kotlin `2.0.21`（`huarangmeng:latex-renderer` 需 Kotlin 2.1+/2.4+，`jlatexmath-android` 为 GPL-2.0 均未采用） | 仅支持 KaTeX 覆盖的数学语法；单公式超 `2,048` 字符或解析失败时降级显示可读原文（块级带“公式解析失败，已显示原文”提示，行内退回等宽 `$...$`） |
| 图片系统保存 | Android SAF `ActivityResultContracts.CreateDocument` | Android 原生 | 0 新增依赖 | 从阶段 2 持久化私有路径复制字节到用户通过系统保存选择器指定的目标 URI | 仅导出单张已确认可读图片；`file_paths.xml` 已移除 `<files-path>`，不再通过 `FileProvider` 开放 `filesDir` 私有目录 |

## 本次交付与安全边界

- **复制能力**：
  - 每条消息提供**回答复制**按钮（仅复制消息正文 `message.text`，不混入思考过程或状态标签）。
  - 每个 Markdown 代码块提供**复制代码**按钮（精确复制原始代码文本，保留缩进与换行、不含围栏符号）。
- **历史搜索（标题 + 活跃消息正文）**：
  - 确定搜索范围为**对话标题 + 活跃消息正文（`active = 1`）**，并在命中正文时展示匹配片段摘要。
  - 在查询入口清理控制字符、限制长度 `≤200` 字符，并对 SQLite `LIKE` 通配符 `%`、`_`、`\` 做 `ESCAPE '\'` 转义，防止 `%` 误匹配全部对话或异常输入拖慢查询。
- **Markdown、代码高亮与公式渲染**：
  - 在 `Dispatchers.Default` 异步解析 Markdown、高亮和 RaTeX 公式，配合 `LruCache` 缓存（Markdown 128、高亮 128、公式 256），长历史滚动与长代码不阻塞主线程，流式输出时不闪烁重置。
  - 预处理阶段先在代码块/行内代码之外提取 `$$...$$` 与 `$...$`，避免 CommonMark 破坏下标 `_` 和反斜杠；货币 `$5 和 $10`、转义 `\$x\$` 与代码内 `$...$` 保持原样；未闭合 `$$`/`$`/围栏与深层嵌套（上限 16 层）安全降级不崩溃。
  - 原始 HTML 块/行内标签（如 `<script>`、`<img onerror=...>`）严格作为字面纯文本渲染，绝不执行脚本或渲染 HTML。
- **真实推理内容独立存储与折叠展示**：
  - Room 无损升级 `v5 → v6`（新增 `messages.reasoning TEXT NOT NULL DEFAULT ''`，保留完整 `v2 → v3 → v4 → v5 → v6` 迁移链）。
  - `Api.parseDelta` 与 `streamChat` 独立解析 OpenAI 兼容流式字段 `reasoning_content` / `reasoning`；未返回时保持空串，**绝不把普通回答推测或伪造为推理过程**；后续多轮请求的上下文历史仅发送正文，不回传推理内容。
  - `ChatViewModel` 将推理增量纳入 1 秒检查点落盘、停止生成（`stopped`）保存以及异常中断（`interrupted`）恢复。
  - `ReasoningCard` 仅在真实存在推理内容时展示，默认折叠，支持随时展开/收起。
- **图片预览与系统保存**：
  - 复用阶段 2 持久化附件引用；预览图片时提供“保存图片”入口，调用 Android 系统 `CreateDocument` 导出字节，清理危险文件名字符并按真实 MIME 补齐扩展名。
  - 收窄 `app/src/main/res/xml/file_paths.xml` 至仅 `<cache-path>`，`FileProvider` 拒绝访问 `filesDir/picked`。

## 自动测试与构建结果

全量验证命令：

```powershell
.\gradlew.bat :core:test :app:testDebugUnitTest :app:connectedDebugAndroidTest :app:lintDebug :app:assembleDebug --no-daemon
```

结果：`BUILD SUCCESSFUL`，**86 个自动测试全部通过，0 失败 / 0 跳过**；设备为 `Medium_Phone_API_37.0` 模拟器（Android 17 / API 37）。

| 测试组 | 条数 | 新增 / 回归覆盖 |
| --- | ---: | --- |
| core `CoreTest` | 4 | 原有能力、导出、响应校验回归 |
| app `ProviderInputTest` | 1 | 配置输入校验回归 |
| app `ApiTest` | 10（+2） | 新增 `reasoning_content` / `reasoning` 独立解析、非字符串拒绝、不伪造推理、流式双回调分离 |
| app `AttachmentContentTest` | 3 | UTF-8/BOM 原文、非白名单拒绝、历史限额回归 |
| app `ChatLogicTest` | 4 | 消息去重、失效模型、历史图片回归 |
| app `DocumentParserTest` | 4 | 阶段 3 DOCX/范围解析回归 |
| app `MarkdownParserTest`（新增） | 6 | 标题/列表/表格/代码块解析、行内/块级公式提取与下标保护（货币/转义/代码内不误判）、HTML/脚本纯文本隔离、未闭合公式/围栏与 60 层嵌套安全降级、多语言代码高亮与超长代码跳过保护、搜索规范化/通配符转义/摘要与导出文件名清理 |
| Android `MigrationTest` | 4（+1） | 升级 `v2 → v6` 全链验证 + 新增 `v5 → v6` 保留历史消息/草稿并补空 `reasoning` |
| Android `Phase2DataTest` | 8 | 数据持久化、草稿与检查点恢复回归 |
| Android `PickedTest` | 5 | 附件复制、MIME、超时取消与清理回归 |
| Android `ChatViewModelTest` | 27 | 阶段 1–2B 全量会话与附件闭环回归 |
| Android `DocumentIntegrationTest` | 5 | 阶段 3 PDF/DOCX/OCR 集成回归 |
| Android `Phase4IntegrationTest`（新增） | 5 | 200+ 对话标题+正文搜索与 `%`/`_`/`\` 转义性能验证、推理流式/1 秒检查点/停止/重建恢复/不伪造/不串入下轮请求/中断恢复、真实 Android 原生 RaTeX 行内与块级公式 Canvas 渲染 + 损坏/未知命令/超长公式降级、`MainActivity` 聚焦剪贴板回答与代码精确复制、持久化图片导出字节校验 + `FileProvider` 拒绝暴露 `filesDir/picked` |

Lint：**0 错误、18 警告**（与 `v1.3` 基线一致，阶段 4 未引入任何新警告，未关闭任何规则）。

调试 APK 大小：`dist/ChatMe-v1.4.apk` = **82,705,607 字节（78.87 MiB）**；APK SHA-256：`f9503e6a8c052a47e681703796b039be0f1b0229f3701c3db9a9b5e379c643aa`；签名证书与 `v1.1` / `v1.2` / `v1.3` 一致（SHA-256：`062dd68f982a2aa61962c628723cbf9f39f837345d66b4482e08b6b0b913fce7`）。在 `Medium_Phone_API_37.0` 模拟器执行 `adb install -r` 与冷启动检查通过（`Status: ok`，`TotalTime: 2206 ms`，无 `AndroidRuntime` 报错）。

## 尚未验收与已知限制

- **真实推理模型接口与实体手机尚未验收**：流式推理（DeepSeek / OpenAI 兼容 `reasoning_content` / `reasoning`）、长对话真机滑动帧率与系统 SAF 保存选择器真机交互尚未在实体手机 + 真实密钥环境下实测。
- **未执行 Compose UI 交互点击测试**：本次 Android 仪器测试覆盖了 `MainActivity` 启动与聚焦剪贴板、真实 RaTeX Canvas 渲染、搜索 DAO/ViewModel、推理流式与图片导出函数，但未编写针对折叠按钮/搜索输入框/代码块复制按钮的 UI 树点击测试。
- **通用调试包体积增大**：集成离线中文 OCR 与多 ABI `libratex_ffi.so` 后调试包为 `78.87 MiB`，后续正式发布前需开启 ABI 分包 / AAB。
