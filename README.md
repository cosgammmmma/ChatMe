# ChatMe

给自己和朋友用的安卓聊天应用。手机直接连你自己的 DeepSeek、Anthropic、Gemini、OpenAI 兼容接口或本机/局域网本地推理服务（如 Ollama / LM Studio）。没有账号，也没有额外服务器。

当前版本：GitHub [v1.6](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.6)（1.6.0 / versionCode 7）。安装包使用与 v1.0–v1.5 相同的调试签名，不上架应用商店；原 v1.0–v1.5 保留。

## v1.6 功能

- **多服务商与多协议（v1.6 升级）**：
  - 原生支持 **OpenAI 兼容**、**Anthropic（Claude）** 与 **Gemini** 三种接口协议，内置 DeepSeek、Kimi、智谱、阿里云百炼、豆包、MiniMax、阶跃星辰、腾讯混元、OpenAI、Claude (Anthropic)、Gemini (原生 / OpenAI 兼容)、xAI、Mistral、Ollama (本地)、LM Studio (本地) 等预设。
  - 公网地址强制 HTTPS，禁用 HTTP/SSL 重定向防密钥泄漏；仅对本机/局域网（loopback / RFC1918 / IPv6 ULA）开放明文 HTTP 并允许留空 API 密钥。
  - 密钥保存在本机加密存储（排除系统备份与换机传输），支持手动添加/编辑/删除自定义模型、显示/隐藏模型、搜索筛选与刷新失败保留缓存。
- **自定义路由模式与提示词（v1.6 新增）**：
  - 支持在设置中配置多套**路由模式**（不同“情况”映射到不同服务商/模型/思考档位），对话中可在模型选择器直接切换模式及情况。
  - 支持**全局背景提示词**与**单对话独立背景提示词**（优先级：本对话 > 全局 > 默认）以及**对话重命名**。
- **高级参数、上下文窗口与 Token 用量（v1.6 新增）**：
  - 支持全局配置 `Temperature`、`Top-P`、`最大输出 Token` 与`上下文消息上限`（自动裁剪历史并保持首条 `user` 轮次合法）。
  - 自动解析并持久化三协议返回的输入/输出 Token 用量，在助手消息下方展示。
- **导出与无密钥备份（v1.6 新增）**：
  - 支持将当前对话活跃分支通过 Android SAF 导出为 **Markdown (`.md`)** 或 **JSON (`.json`)**（不含密钥与本地私有路径）。
  - 支持在「参数与数据」中导出/恢复**无密钥全量备份**（包含服务地址/协议、模型、路由模式、参数与全部对话/分支，严格不包含 API 密钥与本地附件原文件，带 20 MiB 上限、URL 安全校验与事务性恢复）。
- **流畅度与交互体验（v1.6 升级）**：
  - 流式输出 UI 节流刷新、Math/Markdown 缓存与列表结构隔离、接近底部智能自动跟随滚动、正文 URL 点击外部打开、多张图片真流式 Base64 编码上传（降低内存峰值）。
  - 历史搜索升级为**全分支检索 + 250ms 防抖**，可搜到历史分支中的消息内容。
- **编辑与分支（v1.5）**：
  - 支持对任意用户问题**编辑并重新生成**、对任意助手回复**重新生成 / 失败重试**，原路径完整保留，支持 `< 当前/总数 >` 切回分支及删除消息/子树。
  - Room 无损升级至 **v9**（保留 `v2 → v3 → v4 → v5 → v6 → v7 → v8 → v9` 完整迁移链）。
- **Markdown / 公式 / 文档与图片附件（v1.3–v1.4）**：
  - 支持 Markdown、18 种语言代码高亮、原生 Canvas LaTeX 数学公式渲染（RaTeX，无 WebView）、消息/代码块一键复制、真实推理过程折叠展示、SAF 图片保存。
  - 支持图片（PNG/JPEG/WebP/GIF，≤5 MiB）、UTF-8 文本/代码、文本/扫描 PDF（含离线中英文 OCR 与页码范围选择）及 DOCX 附件，带完整安全校验与超时保护。

发给模型的内容会送到你填写的接口。

## 安装

需要 Android 8.0 及以上。从 [v1.6 发布页](https://github.com/cosgammmmma/ChatMe/releases/tag/v1.6) 下载安装包，传到手机并允许安装未知来源应用后安装：

- `ChatMe-v1.6-arm64-r8.apk`（**推荐日常手机使用**，约 24 MiB，仅含 `arm64-v8a` 并启用 R8 代码与资源压缩）。
- `ChatMe-v1.6.apk`（全 ABI 调试版，约 79 MiB，已在模拟器完成 71/71 全套插桩测试，可作兼容兜底）。

两个包均使用与 v1.0–v1.5 相同的调试签名，可直接覆盖升级，无需卸载；数据库升级至 Room v9 后请勿直接降级到旧版 APK。

## 自己编译

需要 JDK 21。

```
gradlew.bat :app:assembleDebug
gradlew.bat :app:assembleRelease
```

调试包在 `app/build/outputs/apk/debug/app-debug.apk`，精简发布包在 `app/build/outputs/apk/release/app-release-unsigned.apk`。

v1.6 本地副本：`dist/ChatMe-v1.6.apk` 与 `dist/ChatMe-v1.6-arm64-r8.apk`（原 v1.0–v1.5 副本保留）。数据库为 Room v9，保留 v2 → v9 无损迁移链；**不要用旧 APK 降级打开 v9 数据库**。

分阶段记录与验证见：[v1.2v2.md](v1.2v2.md)、[V1.2-AUDIT.md](V1.2-AUDIT.md)、[PHASE1-VERIFICATION.md](PHASE1-VERIFICATION.md)、[PHASE2A-VERIFICATION.md](PHASE2A-VERIFICATION.md)、[PHASE2B-VERIFICATION.md](PHASE2B-VERIFICATION.md)、[PHASE3-VERIFICATION.md](PHASE3-VERIFICATION.md)、[PHASE4-VERIFICATION.md](PHASE4-VERIFICATION.md)、[PHASE5-VERIFICATION.md](PHASE5-VERIFICATION.md)。

## 已知限制

- 无密钥备份恢复采用按 ID 合并（upsert）策略，不含本地附件原文件；跨设备恢复后需重新填写公网服务 API 密钥。
- 为防止密钥泄漏与降级，网络请求禁用 HTTP 3xx 自动重定向；强杀瞬间尚未写盘的草稿或检查点之后的回复仍可能丢失。
- R8 精简 `arm64-v8a` 包已完成构建、静态检查与签名校验，但尚未在实体 `arm64-v8a` 手机上实装验收，若遇混淆兼容问题请回退使用全量版 `ChatMe-v1.6.apk`。
