# 恰米 · ChatMe

[产品纲领](docs/product-charter.md) · [改造方案](docs/refactor-plan.md) · [架构与写点](docs/architecture.md) · [更新日志](CHANGELOG.md)

Android 直连大模型 API 的手机 AI 助手，无需 ChatMe 账号或中转服务器。当前代码基线为 **3.1.0（19）**，Android 8.0 起，正式包仅 ARM64。

**核心方向**：给能拿到大模型 API 的普通用户提供开箱即用的手机助手体验——填上 API Key 就能处理截图/通知/文档提取、联网与网页总结、日常计算与写作翻译。架构上持续向**乐高式内部插件化**与**可中途插话的循环式 Agent（Agent Loop）**演进，详见 [改造方案](docs/refactor-plan.md)。

**兼容提示**：已装 2.x 请保留原应用。3.x 与已发布的 2.x 同为 `app.chatme`，签名不同，不能覆盖安装或共存；3.x 只接受 v2 备份，不能恢复 v1。

## 当前基线能力（3.1.0）

1. **免配置预设与直连**：内置主流服务商预设（OpenAI 兼容、Anthropic、Gemini 及本地 Ollama/LM Studio），填 Key 自动拉取并选定推荐模型。公网强制 HTTPS，本机与局域网允许 HTTP 和空密钥。
2. **多格式材料与系统分享**：支持从其他 App 直接分享图片、文本、代码、PDF 和 DOCX（扫描 PDF 支持离线中英文 OCR）；支持分支编辑、重新生成、历史搜索和 Markdown / JSON 导出。
3. **联网、本地工具与技能**：内置原生联网透传、公网 HTTPS 网页正文抓取与可选搜索 API；内置精确计算器、单位换算、日期时间、清单等无副作用自动执行工具，以及 `SKILL.md` 技能中心。备份按会话分批导出（不含密钥、未发送草稿、附件原件或外观）。

## 文档导航

| 目标 | 文档 |
|---|---|
| 了解产品愿景与验收标准 | [产品纲领](docs/product-charter.md) |
| 了解乐高插件与循环 Agent 改造方案 | [改造方案](docs/refactor-plan.md) |
| 开发约定与工程底线 | [AGENTS.md](AGENTS.md) |
| 查看当前架构、源码索引与持久化写点 | [架构、索引与写点](docs/architecture.md) |
| 构建、测试、设备与性能验收 | [Windows 开发与验证](docs/development-guide.md) |

主题设计参考 [众生行记](https://github.com/Funkierry/the-masses-travels) 与 [Rhine Lab Codex Theme](https://github.com/Galaxy-2001/Rhine-Lab-Codex-Theme/releases/tag/v1.2.0)。[厂商图标许可](app/src/main/assets/licenses/lobe-icons.txt)
